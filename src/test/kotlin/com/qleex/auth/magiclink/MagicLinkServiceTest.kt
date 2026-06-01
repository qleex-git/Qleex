package com.qleex.auth.magiclink

import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.security.authentication.BadCredentialsException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class MagicLinkServiceTest {

    private val now = Instant.parse("2026-06-01T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val repository = mock<MagicLinkTokenRepository>()
    private val properties = MagicLinkProperties(enabled = true, ttlSeconds = 600, requestLimit = 5, requestLimitWindowSeconds = 600, cooldownSeconds = 60)
    private val service = MagicLinkService(repository, properties, clock)

    // ---- issue ----

    @Test
    fun `issue persists a hashed token bound to the lower-cased email + context`() {
        whenever(repository.findFirstByIdentifierOrderByCreatedAtDesc(any())).doReturn(null)
        whenever(repository.countByIdentifierAndCreatedAtAfter(any(), any())).doReturn(0L)

        val issued = service.issue("  Alice@Example.COM ", AccountContext.MASTER, "95.1.2.0/24", "ua")

        assertNotNull(issued.rawToken)
        assertEquals(now.plusSeconds(600), issued.expiresAt)
        val captor = argumentCaptor<MagicLinkToken>()
        verify(repository).save(captor.capture())
        val saved = captor.firstValue
        assertEquals("alice@example.com", saved.identifier)
        assertEquals(AccountContext.MASTER, saved.accountContext)
        assertEquals("95.1.2.0/24", saved.requestIpPrefix)
        // token stored only as hash — never the raw token
        assertFalse(saved.tokenHash.contains(issued.rawToken))
        assertNull(saved.consumedAt)
    }

    @Test
    fun `issue is rejected within the cooldown window`() {
        val recent = MagicLinkToken(
            identifier = "a@b.com", accountContext = AccountContext.CLIENT, tokenHash = "h",
            expiresAt = now.plusSeconds(600), createdAt = now.minusSeconds(10),
        )
        whenever(repository.findFirstByIdentifierOrderByCreatedAtDesc(any())).doReturn(recent)

        assertThrows(BusinessRuleException::class.java) {
            service.issue("a@b.com", AccountContext.CLIENT, null, null)
        }
        verify(repository, org.mockito.kotlin.never()).save(any())
    }

    @Test
    fun `issue is rejected when the per-identifier request limit is hit`() {
        whenever(repository.findFirstByIdentifierOrderByCreatedAtDesc(any())).doReturn(null)
        whenever(repository.countByIdentifierAndCreatedAtAfter(any(), any())).doReturn(5L)

        assertThrows(BusinessRuleException::class.java) {
            service.issue("a@b.com", AccountContext.CLIENT, null, null)
        }
    }

    // ---- consume ----

    private fun storedToken(
        consumedAt: Instant? = null,
        expiresAt: Instant = now.plusSeconds(300),
        ip: String? = "95.1.2.0/24",
        ua: String? = "ua",
        ctx: AccountContext = AccountContext.CLIENT,
    ) = MagicLinkToken(
        identifier = "a@b.com", accountContext = ctx, tokenHash = "h",
        expiresAt = expiresAt, consumedAt = consumedAt, createdAt = now.minusSeconds(30),
        requestIpPrefix = ip, requestUserAgentShort = ua,
    )

    @Test
    fun `consume marks single-use + returns identifier and authoritative context`() {
        val token = storedToken(ctx = AccountContext.MASTER)
        whenever(repository.findByTokenHashForUpdate(any())).doReturn(token)

        val result = service.consume("raw", "95.1.2.0/24", "ua")

        assertEquals("a@b.com", result.identifier)
        assertEquals(AccountContext.MASTER, result.accountContext)
        assertFalse(result.deviceMismatch)
        assertEquals(now, token.consumedAt) // flipped → single-use
        verify(repository).save(token)
    }

    @Test
    fun `consume of an unknown token → generic BadCredentials`() {
        whenever(repository.findByTokenHashForUpdate(any())).doReturn(null)
        assertThrows(BadCredentialsException::class.java) { service.consume("raw", null, null) }
    }

    @Test
    fun `consume of an expired token → generic BadCredentials`() {
        whenever(repository.findByTokenHashForUpdate(any())).doReturn(storedToken(expiresAt = now.minusSeconds(1)))
        assertThrows(BadCredentialsException::class.java) { service.consume("raw", "95.1.2.0/24", "ua") }
    }

    @Test
    fun `consume of an already-used token → generic BadCredentials (single-use)`() {
        whenever(repository.findByTokenHashForUpdate(any())).doReturn(storedToken(consumedAt = now.minusSeconds(5)))
        assertThrows(BadCredentialsException::class.java) { service.consume("raw", "95.1.2.0/24", "ua") }
    }

    @Test
    fun `consume flags device mismatch when ip-prefix differs (soft signal, still succeeds)`() {
        whenever(repository.findByTokenHashForUpdate(any())).doReturn(storedToken(ip = "10.0.0.0/24"))
        val result = service.consume("raw", "95.1.2.0/24", "ua")
        assertTrue(result.deviceMismatch)
    }

    @Test
    fun `consume does NOT flag mismatch when the consume request has no IP (no info, not a mismatch)`() {
        whenever(repository.findByTokenHashForUpdate(any())).doReturn(storedToken(ip = "95.1.2.0/24", ua = "ua"))
        val result = service.consume("raw", null, null)
        assertFalse(result.deviceMismatch)
    }

    // ---- purgeStale ----

    @Test
    fun `purgeStale cutoff is the rate-limit window when it is the larger retention`() {
        whenever(repository.deleteCreatedBefore(any())).doReturn(3)
        service.purgeStale()
        val captor = argumentCaptor<Instant>()
        verify(repository).deleteCreatedBefore(captor.capture())
        // default props: window 600s > cooldown 60s → retain the window
        assertEquals(now.minusSeconds(600), captor.firstValue)
    }

    @Test
    fun `purgeStale never erodes the cooldown when cooldown is mis-configured larger than the window`() {
        // Operator sets a 30-min cooldown inside a 10-min window. A window-only cutoff
        // would purge rows still inside the cooldown, letting a user bypass it; the
        // maxOf guard retains by the longer of the two.
        val svc = MagicLinkService(
            repository,
            MagicLinkProperties(enabled = true, requestLimitWindowSeconds = 600, cooldownSeconds = 1800),
            clock,
        )
        whenever(repository.deleteCreatedBefore(any())).doReturn(0)
        svc.purgeStale()
        val captor = argumentCaptor<Instant>()
        verify(repository).deleteCreatedBefore(captor.capture())
        assertEquals(now.minusSeconds(1800), captor.firstValue)
    }
}
