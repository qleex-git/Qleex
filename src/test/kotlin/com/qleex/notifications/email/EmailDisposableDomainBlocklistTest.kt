package com.qleex.notifications.email

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * Behavioural contract for [EmailDisposableDomainBlocklist] (PR-35 §9.3 row 5):
 *  - Disabled flag → silent no-op + disabled counter.
 *  - Enabled, disposable domain → throws EMAIL_DISPOSABLE_DOMAIN_BLOCKED.
 *  - Enabled, non-disposable domain → silent allow + ok counter.
 *  - Domain extraction is lowercase + trim; uppercase / mixed-case still match.
 *  - Malformed email (no @) → silent no-op + malformed counter.
 */
class EmailDisposableDomainBlocklistTest {

    private val meterRegistry = SimpleMeterRegistry()

    private fun blocker(enabled: Boolean) = EmailDisposableDomainBlocklist(
        meterRegistry = meterRegistry,
        enabled = enabled,
    )

    @Test
    fun `disabled flag — disposable address passes through, disabled counter increments`() {
        // Off-by-default posture: the bean is wired but the rejector is dark
        // until product turns it on per-environment.
        val blocklist = blocker(enabled = false)

        blocklist.recordAndCheck("attacker@mailinator.com")

        assertEquals(
            1.0,
            meterRegistry.counter(EmailDisposableDomainBlocklist.METRIC_CHECKED, "result", "disabled").count(),
        )
        // Blocked counter MUST stay at zero — the rejector didn't actually fire.
        val blockedTotal = meterRegistry.find(EmailDisposableDomainBlocklist.METRIC_BLOCKED)
            .counters().sumOf { it.count() }
        assertEquals(0.0, blockedTotal)
    }

    @Test
    fun `enabled — disposable domain throws EMAIL_DISPOSABLE_DOMAIN_BLOCKED + blocked counter`() {
        val blocklist = blocker(enabled = true)

        val ex = assertThrows(BusinessRuleException::class.java) {
            blocklist.recordAndCheck("attacker@mailinator.com")
        }
        assertEquals(ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED, ex.errorCode)
        assertEquals(1.0, meterRegistry.counter(EmailDisposableDomainBlocklist.METRIC_BLOCKED).count())
    }

    @Test
    fun `enabled — Yandex domain (real provider) is allowed, ok counter increments`() {
        // yandex.ru is in EXEMPT_DOMAINS for the per-domain throttle (PR-30)
        // because legitimate. It MUST NOT be in the disposable blocklist either
        // — that would lock out a huge segment of Russian users.
        val blocklist = blocker(enabled = true)

        blocklist.recordAndCheck("user@yandex.ru")

        assertEquals(
            1.0,
            meterRegistry.counter(EmailDisposableDomainBlocklist.METRIC_CHECKED, "result", "ok").count(),
        )
        val blockedTotal = meterRegistry.find(EmailDisposableDomainBlocklist.METRIC_BLOCKED)
            .counters().sumOf { it.count() }
        assertEquals(0.0, blockedTotal)
    }

    @Test
    fun `enabled — Gmail allowed`() {
        val blocklist = blocker(enabled = true)

        blocklist.recordAndCheck("user@gmail.com")

        val blockedTotal = meterRegistry.find(EmailDisposableDomainBlocklist.METRIC_BLOCKED)
            .counters().sumOf { it.count() }
        assertEquals(0.0, blockedTotal)
    }

    @Test
    fun `enabled — domain match is case-insensitive (Mailinator vs mailinator)`() {
        val blocklist = blocker(enabled = true)

        val ex = assertThrows(BusinessRuleException::class.java) {
            blocklist.recordAndCheck("attacker@Mailinator.COM")
        }
        assertEquals(ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED, ex.errorCode)
    }

    @Test
    fun `enabled — all DISPOSABLE_DOMAINS entries trigger the reject (pinning the set)`() {
        // Pin each entry in DISPOSABLE_DOMAINS — a future cleanup
        // accidentally dropping one would silently allow that
        // disposable provider through.
        val blocklist = blocker(enabled = true)

        for (domain in EmailDisposableDomainBlocklist.DISPOSABLE_DOMAINS) {
            val ex = assertThrows(BusinessRuleException::class.java) {
                blocklist.recordAndCheck("user@$domain")
            }
            assertEquals(
                ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED, ex.errorCode,
                "$domain should be blocked but wasn't",
            )
        }
    }

    @Test
    fun `enabled — malformed email returns silently with malformed counter`() {
        val blocklist = blocker(enabled = true)

        blocklist.recordAndCheck("no-at-sign-here")
        blocklist.recordAndCheck("trailing-at@")
        blocklist.recordAndCheck("")

        assertEquals(
            3.0,
            meterRegistry.counter(EmailDisposableDomainBlocklist.METRIC_CHECKED, "result", "malformed").count(),
        )
    }

    @Test
    fun `DISPOSABLE_DOMAINS contains Mailinator family (regression guard)`() {
        // Lock the canonical example from the KDoc — a refactor accidentally
        // dropping the headline entry should fail this test.
        assertEquals(true, "mailinator.com" in EmailDisposableDomainBlocklist.DISPOSABLE_DOMAINS)
    }

    @Test
    fun `DISPOSABLE_DOMAINS does NOT contain known forwarding services`() {
        // Apple Hide My Email, Firefox Relay, SimpleLogin are privacy-preserving
        // aliases for real inboxes — they are NOT disposable. Catching a future
        // PR that confuses the two categories.
        assertEquals(false, "privaterelay.appleid.com" in EmailDisposableDomainBlocklist.DISPOSABLE_DOMAINS)
        assertEquals(false, "relay.firefox.com" in EmailDisposableDomainBlocklist.DISPOSABLE_DOMAINS)
        assertEquals(false, "simplelogin.io" in EmailDisposableDomainBlocklist.DISPOSABLE_DOMAINS)
    }
}
