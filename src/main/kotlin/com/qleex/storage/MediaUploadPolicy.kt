package com.qleex.storage

import com.qleex.common.exception.BusinessRuleException
import java.util.UUID

object MediaUploadPolicy {
    val ALLOWED_IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp")
    const val MAX_FILE_SIZE = 5L * 1024 * 1024

    fun generateKey(prefix: String, userId: UUID, ext: String): String =
        "$prefix/$userId/${UUID.randomUUID()}.$ext"

    fun validateContentType(contentType: String) {
        if (contentType !in ALLOWED_IMAGE_TYPES)
            throw BusinessRuleException("Допустимые форматы: JPEG, PNG, WebP")
    }

    fun validateKeyOwnership(key: String, userId: UUID) {
        if (!key.contains("/$userId/"))
            throw BusinessRuleException("Недопустимый владелец ключа хранилища")
    }

    fun extensionFromContentType(contentType: String): String = when (contentType) {
        "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg"
    }
}
