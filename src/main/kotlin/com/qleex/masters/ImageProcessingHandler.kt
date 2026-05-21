package com.qleex.masters

import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.ImageProcessingData
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.storage.ImageMagicBytes
import com.qleex.storage.MediaUploadPolicy
import com.qleex.storage.StorageService
import net.coobird.thumbnailator.Thumbnails
import org.slf4j.LoggerFactory
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

@Component
class ImageProcessingHandler(
    private val storageService: StorageService,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val objectMapper: ObjectMapper,
    private val cacheManager: CacheManager,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.IMAGE_PROCESSING_REQUESTED)

    override fun handle(type: DomainEventType, payload: String) {
        val data = objectMapper.readValue(payload, ImageProcessingData::class.java)

        log.info("Processing image for photo={}, key={}", data.photoId, data.storageKey)

        // Wave 2b.5 — entity-level idempotency guard. If a prior outbox
        // invocation already produced the thumb/medium variants (or
        // rejected the upload), short-circuit here so an outbox replay
        // doesn't re-download the original, re-resize, and re-PUT to S3.
        // This is the "early-exit if portfolio_photos.thumbnailUrl IS NOT
        // NULL" recommended by the Wave 0 baseline. We deliberately load
        // BEFORE the size HEAD-check so a deleted-after-publish photo is
        // a no-op rather than wasting an S3 HEAD round-trip.
        val photoSnapshot = masterPortfolioPhotoRepository.findById(data.photoId).orElse(null)
        if (photoSnapshot == null) {
            log.warn("Photo {} not found (deleted before processing), skipping", data.photoId)
            return
        }
        if (photoSnapshot.moderationStatus == ModerationStatus.REJECTED) {
            log.debug("Photo {} already rejected, skipping replay", data.photoId)
            return
        }
        if (photoSnapshot.thumbnailUrl != null && photoSnapshot.mediumUrl != null) {
            log.debug("Photo {} already has variants, skipping replay", data.photoId)
            return
        }

        // F81: HEAD-check the object size BEFORE downloading. Presigned-URL upload
        // declares contentLength as advisory only — AWS S3 does not enforce it on
        // PUT, so an attacker can upload arbitrarily large bodies through a 5 MB
        // presign. Without this guard we would load N×heap (orig + thumb + medium
        // ByteArrays) on a single image-processing tick. Reject oversized objects
        // before the resource cost lands on the JVM.
        val size = storageService.getObjectSize(data.storageKey)
        if (size == null) {
            log.warn("S3 object missing for photo={}, key={}", data.photoId, data.storageKey)
            rejectPhoto(data)
            return
        }
        if (size > MediaUploadPolicy.MAX_FILE_SIZE) {
            log.warn(
                "S3 object exceeds MAX_FILE_SIZE for photo={}, key={}, size={} > {}",
                data.photoId, data.storageKey, size, MediaUploadPolicy.MAX_FILE_SIZE,
            )
            rejectPhoto(data)
            return
        }

        val originalBytes = storageService.downloadObject(data.storageKey)

        if (!ImageMagicBytes.isValidImage(originalBytes)) {
            log.warn("Invalid image magic bytes for photo={}, key={}", data.photoId, data.storageKey)
            rejectPhoto(data)
            return
        }

        val thumbOut = ByteArrayOutputStream()
        Thumbnails.of(ByteArrayInputStream(originalBytes))
            .size(200, 200)
            .keepAspectRatio(true)
            .outputFormat("jpg")
            .toOutputStream(thumbOut)

        val mediumOut = ByteArrayOutputStream()
        Thumbnails.of(ByteArrayInputStream(originalBytes))
            .size(800, 800)
            .keepAspectRatio(true)
            .outputFormat("jpg")
            .toOutputStream(mediumOut)

        val keyParts = PortfolioKeyParts.parse(data.storageKey)
        val thumbKey = keyParts.thumbKey
        val mediumKey = keyParts.mediumKey

        storageService.uploadObject(thumbKey, thumbOut.toByteArray(), "image/jpeg")
        storageService.uploadObject(mediumKey, mediumOut.toByteArray(), "image/jpeg")

        val photo = masterPortfolioPhotoRepository.findById(data.photoId).orElse(null) ?: run {
            log.warn("Photo {} not found, skipping variant update", data.photoId)
            return
        }
        photo.thumbnailUrl = storageService.getPublicUrl(thumbKey)
        photo.mediumUrl = storageService.getPublicUrl(mediumKey)
        masterPortfolioPhotoRepository.save(photo)

        // Evict cached master profile so clients immediately see the processed variants
        evictMasterCache(data.masterId)

        log.info("Image processing complete for photo={}: thumb={} medium={}", data.photoId, thumbKey, mediumKey)
    }

    private fun rejectPhoto(data: ImageProcessingData) {
        val photo = masterPortfolioPhotoRepository.findById(data.photoId).orElse(null)
        if (photo == null) {
            log.warn("Photo {} not found during rejection, skipping", data.photoId)
            return
        }

        runCatching { storageService.deleteObject(data.storageKey) }
            .onFailure { log.warn("Failed to delete S3 object {} during rejection: {}", data.storageKey, it.message) }

        photo.moderationStatus = ModerationStatus.REJECTED
        masterPortfolioPhotoRepository.save(photo)

        evictMasterCache(data.masterId)
    }

    private fun evictMasterCache(masterId: UUID) {
        cacheManager.getCache("master-profile")?.evict(masterId)
        cacheManager.getCache("masters-list")?.clear()
    }
}
