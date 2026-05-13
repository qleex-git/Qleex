package com.qleex.notifications.email

import com.qleex.notifications.repository.EmailSuppressionRepository
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.boot.health.contributor.Status

/**
 * Health-check matrix for [EmailHealthIndicator]. UP requires every check to pass;
 * any single failure → DOWN. Tests pin the boundary conditions for each check.
 *
 * The indicator MUST NOT call Postbox HEAD on every probe — confirmed by inspection
 * (no SDK invocation in `health()` body); this test fixture mocks the suppression
 * repo only and exercises the cheap-config-check paths exhaustively.
 */
class EmailHealthIndicatorTest {

    private val suppressionRepo: EmailSuppressionRepository = mock()

    private fun postboxOk() = PostboxProperties(
        endpoint = "https://postbox.cloud.yandex.net",
        region = "ru-central1",
        accessKey = "set",
        secretKey = "set",
        webhookSecret = "set",
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
    )

    private fun unsubscribeOk() = UnsubscribeProperties(secret = "test-secret-min-32-bytes-base64-pad", tokenTtlDays = 30)
    private fun managementOff() = EmailManagementProperties(enabled = false)
    private fun managementOn() = EmailManagementProperties(enabled = true)

    @Test
    fun `UP — all checks pass with management OFF`() {
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val indicator = EmailHealthIndicator(postboxOk(), suppressionRepo, unsubscribeOk(), managementOff())

        val h = indicator.health()
        assertEquals(Status.UP, h.status)
        assertEquals("set", h.details["postboxAccessKey"])
        assertEquals("noreply@qleex.com", h.details["fromAddress"])
        assertEquals(false, h.details["managementEnabled"])
    }

    @Test
    fun `UP — all checks pass with management ON and unsubscribe secret set`() {
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val indicator = EmailHealthIndicator(postboxOk(), suppressionRepo, unsubscribeOk(), managementOn())

        assertEquals(Status.UP, indicator.health().status)
    }

    @Test
    fun `DOWN — postbox access key missing`() {
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val brokenPostbox = postboxOk().copy(accessKey = "")
        val h = EmailHealthIndicator(brokenPostbox, suppressionRepo, unsubscribeOk(), managementOff()).health()

        assertEquals(Status.DOWN, h.status)
        assertEquals("MISSING", h.details["postboxAccessKey"])
    }

    @Test
    fun `DOWN — postbox webhook secret missing`() {
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val brokenPostbox = postboxOk().copy(webhookSecret = "")
        val h = EmailHealthIndicator(brokenPostbox, suppressionRepo, unsubscribeOk(), managementOff()).health()

        assertEquals(Status.DOWN, h.status)
        assertEquals("MISSING", h.details["postboxWebhookSecret"])
    }

    @Test
    fun `DOWN — fromAddress not an email`() {
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val brokenPostbox = postboxOk().copy(defaultFromAddress = "no-at-sign-here")
        val h = EmailHealthIndicator(brokenPostbox, suppressionRepo, unsubscribeOk(), managementOff()).health()

        assertEquals(Status.DOWN, h.status)
        assertEquals("INVALID", h.details["fromAddress"])
    }

    @Test
    fun `DOWN — suppression repo throws`() {
        whenever(suppressionRepo.existsByEmail(any())).thenThrow(RuntimeException("connection refused"))
        val h = EmailHealthIndicator(postboxOk(), suppressionRepo, unsubscribeOk(), managementOff()).health()

        assertEquals(Status.DOWN, h.status)
        assertEquals("UNREACHABLE", h.details["suppressionRepo"])
    }

    @Test
    fun `DOWN — management ON but unsubscribe secret blank`() {
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val brokenUnsubscribe = UnsubscribeProperties(secret = "", tokenTtlDays = 30)
        val h = EmailHealthIndicator(postboxOk(), suppressionRepo, brokenUnsubscribe, managementOn()).health()

        assertEquals(Status.DOWN, h.status)
        assertEquals("MISSING_REQUIRED", h.details["managementSecret"])
    }

    @Test
    fun `UP — management OFF tolerates blank unsubscribe secret`() {
        // Dev/test profiles often have UNSUBSCRIBE_SECRET unset and management off.
        // Health must NOT flag this as DOWN — would page on-call for non-issue.
        whenever(suppressionRepo.existsByEmail(any())).thenReturn(false)
        val brokenUnsubscribe = UnsubscribeProperties(secret = "", tokenTtlDays = 30)
        val h = EmailHealthIndicator(postboxOk(), suppressionRepo, brokenUnsubscribe, managementOff()).health()

        assertEquals(Status.UP, h.status)
    }
}
