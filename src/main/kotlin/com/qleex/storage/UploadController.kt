package com.qleex.storage

import com.github.benmanes.caffeine.cache.Caffeine
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.storage.dto.PresignedUrlRequestDto
import com.qleex.storage.dto.PresignedUrlResponseDto
import com.qleex.users.entity.User
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import io.micrometer.core.instrument.MeterRegistry
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

@RestController
@RequestMapping("/api/v1/app/upload")
class UploadController(
    private val storageService: StorageService,
    private val storageProperties: StorageProperties,
    private val meterRegistry: MeterRegistry,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        // Keep in sync with MediaUploadPolicy.ALLOWED_IMAGE_TYPES and ImageMagicBytes.
        // GIF is intentionally excluded — ImageProcessingHandler pipeline is not tested against animated formats
        // and accepting GIFs here would leave orphan S3 objects when downstream validation rejects them.
        private val ALLOWED_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
        // Object-namespace allowlist. Each maps to an S3 key prefix `<namespace>/original/{userId}/…`.
        private val ALLOWED_PURPOSES = setOf("portfolio", "chat")
    }

    private val uploadBuckets = Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterAccess(120, TimeUnit.MINUTES)
        .build<UUID, Bucket>()

    @PostMapping("/presigned-url")
    fun getPresignedUrl(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PresignedUrlRequestDto,
    ): ResponseEntity<ApiResponse<PresignedUrlResponseDto>> {
        val normalizedType = dto.contentType.lowercase().trim()
        if (normalizedType !in ALLOWED_TYPES) {
            throw BusinessRuleException("Допускаются только изображения (jpeg, png, webp)")
        }
        if (dto.fileSize > MediaUploadPolicy.MAX_FILE_SIZE) {
            throw BusinessRuleException("Размер файла не должен превышать 20 МБ")
        }

        val bucket = uploadBuckets.get(user.id!!) { createBucket() }!!
        if (!bucket.tryConsume(1)) {
            log.warn("Upload rate limit exceeded for userId={}", user.id)
            meterRegistry.counter("upload_rate_limit_blocked_total", "reason", "quota").increment()
            throw BusinessRuleException("Слишком много запросов на загрузку, попробуйте позже")
        }

        val ext = when (normalizedType) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        // S3 key structure: <namespace>/original/{userId}/{uuid}.{ext}
        // namespace ("portfolio" default, or "chat") isolates uploads by purpose so a
        // chat-scoped key can be validated server-side before it's referenced in a message.
        // userId directory enables per-user listing/cleanup (account deletion).
        // UUID filename prevents collisions and hides original filenames.
        val purpose = (dto.purpose ?: "portfolio").lowercase().trim()
        if (purpose !in ALLOWED_PURPOSES) {
            throw BusinessRuleException("Недопустимое назначение загрузки")
        }
        val key = "$purpose/original/${user.id!!}/${UUID.randomUUID()}.$ext"
        val uploadUrl = storageService.generatePresignedUploadUrl(key, normalizedType, dto.fileSize)
        val publicUrl = storageService.getPublicUrl(key)

        return ResponseEntity.ok(
            ApiResponse.success(PresignedUrlResponseDto(uploadUrl = uploadUrl, publicUrl = publicUrl, key = key))
        )
    }

    private fun createBucket(): Bucket {
        val bandwidth = Bandwidth.builder()
            .capacity(storageProperties.uploadRateLimit.toLong())
            .refillGreedy(
                storageProperties.uploadRateLimit.toLong(),
                Duration.ofMinutes(storageProperties.uploadRateLimitWindowMinutes),
            )
            .build()
        return Bucket.builder().addLimit(bandwidth).build()
    }
}
