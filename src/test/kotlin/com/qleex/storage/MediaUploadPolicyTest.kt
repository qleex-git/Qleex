package com.qleex.storage

import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class MediaUploadPolicyTest {

    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val other = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Test
    fun `accepts portfolio key with userId as parent segment`() {
        val key = "portfolio/original/$userId/${UUID.randomUUID()}.jpg"
        assertDoesNotThrow { MediaUploadPolicy.validateKeyOwnership(key, userId) }
    }

    @Test
    fun `accepts review-photos key with userId as parent segment`() {
        val key = "review-photos/$userId/${UUID.randomUUID()}.jpg"
        assertDoesNotThrow { MediaUploadPolicy.validateKeyOwnership(key, userId) }
    }

    @Test
    fun `rejects key owned by different user`() {
        val key = "portfolio/original/$other/${UUID.randomUUID()}.jpg"
        assertThrows<BusinessRuleException> {
            MediaUploadPolicy.validateKeyOwnership(key, userId)
        }
    }

    @Test
    fun `rejects key where userId appears only as substring in filename`() {
        val key = "portfolio/original/$other/$userId.jpg"
        assertThrows<BusinessRuleException> {
            MediaUploadPolicy.validateKeyOwnership(key, userId)
        }
    }

    @Test
    fun `rejects path traversal attempt`() {
        val key = "portfolio/original/$userId/../$other/file.jpg"
        assertThrows<BusinessRuleException> {
            MediaUploadPolicy.validateKeyOwnership(key, userId)
        }
    }

    @Test
    fun `rejects backslash in key`() {
        val key = "portfolio\\original\\$userId\\file.jpg"
        assertThrows<BusinessRuleException> {
            MediaUploadPolicy.validateKeyOwnership(key, userId)
        }
    }

    @Test
    fun `rejects too-short key without parent directory`() {
        val key = "$userId.jpg"
        assertThrows<BusinessRuleException> {
            MediaUploadPolicy.validateKeyOwnership(key, userId)
        }
    }
}
