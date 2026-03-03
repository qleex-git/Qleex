package com.qleex.masters

import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.ImageProcessingData
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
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

        val originalBytes = storageService.downloadObject(data.storageKey)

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

        // Derive variant keys from original key: "portfolio/original/{masterId}/{uuid}.ext"
        val keyParts = data.storageKey.split("/")
        val masterIdStr = keyParts[2]
        val filename = keyParts[3].substringBeforeLast(".")

        val thumbKey = "portfolio/thumb/$masterIdStr/$filename.jpg"
        val mediumKey = "portfolio/medium/$masterIdStr/$filename.jpg"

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

    private fun evictMasterCache(masterId: UUID) {
        cacheManager.getCache("master-profile")?.evict(masterId)
        cacheManager.getCache("masters-list")?.clear()
    }
}
