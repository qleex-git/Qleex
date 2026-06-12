package com.qleex.masters

import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.ImageProcessingData
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.storage.StorageService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import tools.jackson.databind.ObjectMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.*
import javax.imageio.ImageIO

class ImageProcessingHandlerTest {

    private val storageService: StorageService = mock()
    private val photoRepository: MasterPortfolioPhotoRepository = mock()
    private val objectMapper = ObjectMapper()
    private val cacheManager: CacheManager = mock()
    private val cache: Cache = mock()

    private val handler = ImageProcessingHandler(storageService, photoRepository, objectMapper, cacheManager)

    private val photoId: UUID = UUID.randomUUID()
    private val masterId: UUID = UUID.randomUUID()
    private val storageKey = "portfolio/original/$masterId/${UUID.randomUUID()}.jpg"

    @BeforeEach
    fun setUp() {
        whenever(cacheManager.getCache("master-profile")).thenReturn(cache)
        whenever(cacheManager.getCache("masters-list")).thenReturn(cache)
    }

    private fun payload(): String = objectMapper.writeValueAsString(
        ImageProcessingData(photoId = photoId, storageKey = storageKey, masterId = masterId),
    )

    private fun stubPhoto(): MasterPortfolioPhoto {
        val master: MasterProfile = mock()
        val photo = MasterPortfolioPhoto(master = master, url = "https://example.com/photo.jpg", storageKey = storageKey)
        val idField = MasterPortfolioPhoto::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(photo, photoId)
        return photo
    }

    private fun createValidJpeg(): ByteArray {
        val img = BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB)
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "jpg", out)
        return out.toByteArray()
    }

    @Test
    fun `outbox replay short-circuits when photo already has variants`() {
        // Wave 2b.5 — entity-level idempotency. A second outbox invocation
        // for the same photo must NOT re-download + re-resize + re-PUT.
        val photo = stubPhoto().apply {
            thumbnailUrl = "https://example.com/thumb.jpg"
            mediumUrl = "https://example.com/medium.jpg"
        }
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        verify(storageService, never()).downloadObject(any())
        verify(storageService, never()).uploadObject(any(), any(), any())
        verify(photoRepository, never()).save(any())
    }

    @Test
    fun `outbox replay short-circuits when photo was previously REJECTED`() {
        val photo = stubPhoto().apply { moderationStatus = ModerationStatus.REJECTED }
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        verify(storageService, never()).downloadObject(any())
        verify(storageService, never()).uploadObject(any(), any(), any())
        verify(storageService, never()).deleteObject(any())
    }

    @Test
    fun `outbox replay short-circuits when photo was hard-deleted`() {
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.empty())

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        verify(storageService, never()).getObjectSize(any())
        verify(storageService, never()).downloadObject(any())
    }

    @Test
    fun `valid magic bytes proceeds to thumbnail generation normally`() {
        val jpegBytes = createValidJpeg()
        whenever(storageService.downloadObject(storageKey)).thenReturn(jpegBytes)

        val photo = stubPhoto()
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))
        whenever(storageService.getPublicUrl(any())).thenReturn("https://example.com/thumb.jpg")

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        verify(storageService, times(2)).uploadObject(any(), any(), eq("image/jpeg"))
        verify(photoRepository).save(photo)
        assertEquals(ModerationStatus.APPROVED, photo.moderationStatus)
    }

    @Test
    fun `large source is subsampled on decode and still produces both variants`() {
        // 4096px long side → integer subsample factor 2 → decoded bitmap bounded; variants still made.
        val img = BufferedImage(4096, 64, BufferedImage.TYPE_INT_RGB)
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "jpg", out)
        whenever(storageService.downloadObject(storageKey)).thenReturn(out.toByteArray())
        val photo = stubPhoto()
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))
        whenever(storageService.getPublicUrl(any())).thenReturn("https://example.com/thumb.jpg")

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        verify(storageService, times(2)).uploadObject(any(), any(), eq("image/jpeg"))
        assertEquals(ModerationStatus.APPROVED, photo.moderationStatus)
    }

    @Test
    fun `undecodable format (valid magic, no ImageIO reader) skips variants without rejecting`() {
        // Valid WebP magic bytes (RIFF????WEBP) but not a decodable frame — mirrors a real WebP
        // upload on a JVM with no WebP ImageIO reader. Must NOT dead-letter or reject; the photo
        // stays APPROVED and is served via its original url (FE falls back when thumb/medium null).
        val webpMagic = byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0, 0, 0, 0,
            'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
        )
        whenever(storageService.downloadObject(storageKey)).thenReturn(webpMagic)
        val photo = stubPhoto()
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        assertEquals(ModerationStatus.APPROVED, photo.moderationStatus)
        verify(storageService, never()).uploadObject(any(), any(), any())
        verify(storageService, never()).deleteObject(any())
        verify(photoRepository, never()).save(photo)
    }

    @Test
    fun `invalid magic bytes rejects photo and deletes S3 object`() {
        val invalidBytes = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05)
        whenever(storageService.downloadObject(storageKey)).thenReturn(invalidBytes)

        val photo = stubPhoto()
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        assertEquals(ModerationStatus.REJECTED, photo.moderationStatus)
        verify(storageService).deleteObject(storageKey)
        verify(storageService, never()).uploadObject(any(), any(), any())
    }

    @Test
    fun `photo not found during rejection logs warning`() {
        val invalidBytes = byteArrayOf(0x00, 0x01, 0x02, 0x03)
        whenever(storageService.downloadObject(storageKey)).thenReturn(invalidBytes)
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.empty())

        // Should not throw
        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        verify(storageService, never()).deleteObject(any())
        verify(storageService, never()).uploadObject(any(), any(), any())
    }

    @Test
    fun `S3 delete failure during rejection still rejects photo`() {
        val invalidBytes = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05)
        whenever(storageService.downloadObject(storageKey)).thenReturn(invalidBytes)

        val photo = stubPhoto()
        whenever(photoRepository.findById(photoId)).thenReturn(Optional.of(photo))
        whenever(storageService.deleteObject(storageKey)).thenThrow(RuntimeException("S3 error"))

        handler.handle(DomainEventType.IMAGE_PROCESSING_REQUESTED, payload())

        assertEquals(ModerationStatus.REJECTED, photo.moderationStatus)
        verify(photoRepository).save(photo)
    }
}
