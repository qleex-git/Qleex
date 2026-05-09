package com.qleex.notifications

import com.qleex.notifications.entity.EmailSuppression
import com.qleex.notifications.repository.EmailSuppressionRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException

@ExtendWith(MockitoExtension::class)
class EmailSuppressionServiceTest {

    private val repository: EmailSuppressionRepository = mock()
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var service: EmailSuppressionService

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        service = EmailSuppressionService(repository, meterRegistry)
    }

    private fun count(metric: String, reason: String): Double =
        meterRegistry.find(metric).tag("reason", reason).counter()?.count() ?: 0.0

    @Test
    fun `isSuppressed canonicalises email to lowercase and trims whitespace`() {
        whenever(repository.existsByEmail("user@example.com")).thenReturn(true)

        // Multiple input variants must all hit the same canonical key.
        assertTrue(service.isSuppressed("user@example.com"))
        assertTrue(service.isSuppressed("USER@EXAMPLE.COM"))
        assertTrue(service.isSuppressed(" user@example.com "))
        assertTrue(service.isSuppressed("User@Example.Com"))
    }

    @Test
    fun `isSuppressed returns false for non-suppressed addresses`() {
        whenever(repository.existsByEmail("clean@example.com")).thenReturn(false)
        assertFalse(service.isSuppressed("clean@example.com"))
    }

    @Test
    fun `recordHardBounce inserts row with HARD_BOUNCE reason and bounceSubtype`() {
        service.recordHardBounce(
            email = "Bouncer@Example.com",
            bounceSubtype = "MailboxNotFound",
            sourceMessageId = "postbox-msg-001",
        )

        val captor = argumentCaptor<EmailSuppression>()
        verify(repository).save(captor.capture())
        val saved = captor.firstValue
        assertEquals("bouncer@example.com", saved.email)
        assertEquals(EmailSuppression.Reason.HARD_BOUNCE, saved.reason)
        assertEquals("MailboxNotFound", saved.bounceSubtype)
        assertEquals("postbox-msg-001", saved.sourceMessageId)
        assertEquals(1.0, count("notification.email.suppression.added", "HARD_BOUNCE"))
    }

    @Test
    fun `recordComplaint inserts row with COMPLAINT reason and null bounceSubtype`() {
        service.recordComplaint("spammer@example.com", "postbox-msg-002")

        val captor = argumentCaptor<EmailSuppression>()
        verify(repository).save(captor.capture())
        val saved = captor.firstValue
        assertEquals(EmailSuppression.Reason.COMPLAINT, saved.reason)
        assertEquals(null, saved.bounceSubtype)
        assertEquals(1.0, count("notification.email.suppression.added", "COMPLAINT"))
    }

    @Test
    fun `recording the same email twice is idempotent — DataIntegrityViolation swallowed and dup metric incremented`() {
        // First save succeeds.
        service.recordHardBounce("dup@example.com", null, "msg-1")
        // Second save on same key — PK violation. Service must swallow + record dup metric.
        whenever(repository.save(any<EmailSuppression>()))
            .thenThrow(DataIntegrityViolationException("PK violation"))

        service.recordHardBounce("dup@example.com", null, "msg-2")

        assertEquals(1.0, count("notification.email.suppression.dup", "HARD_BOUNCE"))
        assertEquals(1.0, count("notification.email.suppression.added", "HARD_BOUNCE"))
    }

    @Test
    fun `recording blank email is a no-op (defensive — logs, does not save)`() {
        service.recordHardBounce("   ", null, "msg-blank")
        verify(repository, org.mockito.kotlin.never()).save(any<EmailSuppression>())
    }

    @Test
    fun `canonical helper is exposed for tests and matches service-internal normalisation`() {
        assertEquals("user@example.com", EmailSuppressionService.canonical(" User@Example.Com "))
        assertEquals("", EmailSuppressionService.canonical("   "))
    }

    @Test
    fun `recordHardBounce passes sourceMessageId verbatim (no truncation, used for ops triage)`() {
        service.recordHardBounce("a@b.com", null, "very-long-message-id-${"x".repeat(100)}")

        val captor = argumentCaptor<EmailSuppression>()
        verify(repository).save(captor.capture())
        // Service does NOT truncate — the V42 column is VARCHAR(128); writes longer than that
        // will fail at the DB layer (ConstraintViolation) which is the right surface to enforce.
        assertTrue(captor.firstValue.sourceMessageId!!.startsWith("very-long-message-id-"))
    }
}
