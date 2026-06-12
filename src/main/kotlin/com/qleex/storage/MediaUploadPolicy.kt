package com.qleex.storage

import com.qleex.common.exception.BusinessRuleException
import java.util.UUID

object MediaUploadPolicy {
    val ALLOWED_IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    /** Single source of truth for the max upload size across every photo surface (portfolio,
     *  avatar, salon, review, visit). 20 MB covers high-quality example/work photos; the thumbnail
     *  pipeline subsamples on decode so megapixel count never blows the heap (see ImageProcessingHandler). */
    const val MAX_FILE_SIZE = 20L * 1024 * 1024

    fun generateKey(prefix: String, userId: UUID, ext: String): String =
        "$prefix/$userId/${UUID.randomUUID()}.$ext"

    fun validateContentType(contentType: String) {
        if (contentType !in ALLOWED_IMAGE_TYPES)
            throw BusinessRuleException("Допустимые форматы: JPEG, PNG, WebP")
    }

    // Substring check (`key.contains("/$userId/")`) was overly permissive — if a uuid
    // ever ended up embedded in a filename or arbitrary segment, an attacker could craft
    // a key like `portfolio/original/X/{victimId}/{forged}.jpg` that satisfied the
    // substring but not the actual ownership intent. Require userId to be a discrete
    // path segment in the same position UploadController / ReviewController emit it
    // (second-to-last) and forbid traversal markers.
    fun validateKeyOwnership(key: String, userId: UUID) {
        if (key.contains("..") || key.contains("\\")) {
            throw BusinessRuleException("Недопустимый владелец ключа хранилища")
        }
        val segments = key.split('/').filter { it.isNotEmpty() }
        // Expected shape: <prefix...>/<userId>/<filename>
        // Reject if userId is not exactly the parent directory of the filename.
        if (segments.size < 3 || segments[segments.size - 2] != userId.toString()) {
            throw BusinessRuleException("Недопустимый владелец ключа хранилища")
        }
    }

    fun extensionFromContentType(contentType: String): String = when (contentType) {
        "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg"
    }
}
