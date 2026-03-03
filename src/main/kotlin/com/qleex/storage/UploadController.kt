package com.qleex.storage

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.storage.dto.PresignedUrlRequestDto
import com.qleex.storage.dto.PresignedUrlResponseDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/upload")
class UploadController(private val storageService: StorageService) {

    companion object {
        private val ALLOWED_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif")
        private const val MAX_FILE_SIZE = 5L * 1024 * 1024 // 5 MB
    }

    @PostMapping("/presigned-url")
    fun getPresignedUrl(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PresignedUrlRequestDto,
    ): ResponseEntity<ApiResponse<PresignedUrlResponseDto>> {
        val normalizedType = dto.contentType.lowercase().trim()
        if (normalizedType !in ALLOWED_TYPES) {
            throw BusinessRuleException("Only image files are allowed (jpeg, png, webp, gif)")
        }
        if (dto.fileSize > MAX_FILE_SIZE) {
            throw BusinessRuleException("File size must not exceed 5 MB")
        }

        val ext = when (normalizedType) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
        val key = "portfolio/original/${user.id!!}/${UUID.randomUUID()}.$ext"
        val uploadUrl = storageService.generatePresignedUploadUrl(key, normalizedType, dto.fileSize)
        val publicUrl = storageService.getPublicUrl(key)

        return ResponseEntity.ok(
            ApiResponse.success(PresignedUrlResponseDto(uploadUrl = uploadUrl, publicUrl = publicUrl, key = key))
        )
    }
}
