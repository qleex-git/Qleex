package com.qleex.notifications.campaigns

import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

/**
 * PR-§11.5 B2 — unit-level tests for [AudienceQueryService.maskEmail].
 * Database-backed filter assertions live in `AudienceQueryServiceIntegrationTest`.
 */
class AudienceQueryServiceTest {

    private val service = AudienceQueryService(em = mock<EntityManager>())

    @Test
    fun `maskEmail keeps first char and full domain`() {
        assertEquals("j***@example.com", service.maskEmail("john@example.com"))
    }

    @Test
    fun `maskEmail handles 1-char local-part`() {
        assertEquals("***@example.com", service.maskEmail("a@example.com"))
    }

    @Test
    fun `maskEmail handles email without at-sign — returns triple-star`() {
        assertEquals("***", service.maskEmail("not-an-email"))
    }

    @Test
    fun `maskEmail handles empty input`() {
        assertEquals("***", service.maskEmail(""))
    }

    @Test
    fun `maskEmail unicode local-part`() {
        assertEquals("к***@почта.рф", service.maskEmail("кирилл@почта.рф"))
    }

    @Test
    fun `maskEmail preserves multi-dot domain`() {
        assertEquals("u***@sub.domain.qleex.com", service.maskEmail("user@sub.domain.qleex.com"))
    }
}
