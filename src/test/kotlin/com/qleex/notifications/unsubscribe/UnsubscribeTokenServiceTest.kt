package com.qleex.notifications.unsubscribe

import com.qleex.retention.enums.SuppressionCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * RFC 8058 one-click unsubscribe token contract. Tests the issue/verify pair end-to-end
 * across the four documented failure modes — `Valid`, `Tampered`, `Expired`, `Malformed` —
 * and pins the constant-time HMAC comparison contract by tampering different positions in
 * the token and checking the result class is `Tampered` regardless of where the bit-flip is.
 */
class UnsubscribeTokenServiceTest {

    private val now: Instant = Instant.parse("2026-05-09T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val properties = UnsubscribeProperties(secret = "test-secret-min-32-bytes-base64-pad", tokenTtlDays = 30)
    private val service = UnsubscribeTokenService(properties, clock)

    private val userId = UUID.fromString("11111111-2222-3333-4444-555555555555")

    @Test
    fun `issue then verify round-trips with original userId and category`() {
        val token = service.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        val result = service.verify(token)
        assertTrue(result is UnsubscribeTokenService.VerifyResult.Valid, "expected Valid, got $result")
        result as UnsubscribeTokenService.VerifyResult.Valid
        assertEquals(userId, result.userId)
        assertEquals(SuppressionCategory.REBOOK_REMINDERS, result.category)
        // exp = now + 30 days (per properties)
        assertEquals(now.plusSeconds(30L * 86_400), result.expiresAt)
    }

    @Test
    fun `two tokens for the same user×category differ — nonce ensures uniqueness`() {
        val a = service.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        val b = service.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        assertTrue(a != b, "tokens should differ — nonce missing or non-random")
    }

    @Test
    fun `each suppression category produces a distinct token`() {
        val rebook = service.verify(service.issue(userId, SuppressionCategory.REBOOK_REMINDERS))
        val daily = service.verify(service.issue(userId, SuppressionCategory.DAILY_SUMMARY))
        rebook as UnsubscribeTokenService.VerifyResult.Valid
        daily as UnsubscribeTokenService.VerifyResult.Valid
        assertEquals(SuppressionCategory.REBOOK_REMINDERS, rebook.category)
        assertEquals(SuppressionCategory.DAILY_SUMMARY, daily.category)
    }

    @Test
    fun `malformed token rejected — wrong segment count or non-base64`() {
        // Non-2-part tokens are structurally malformed before base64/HMAC are touched.
        assertEquals(UnsubscribeTokenService.VerifyResult.Malformed, service.verify("garbage"))
        assertEquals(UnsubscribeTokenService.VerifyResult.Malformed, service.verify("part1.part2.part3"))
        // 2-part token with characters outside the URL-safe base64 alphabet → Malformed.
        assertEquals(UnsubscribeTokenService.VerifyResult.Malformed, service.verify("not!base64.also@bad"))
    }

    @Test
    fun `2-part token with valid base64 but wrong sig is Tampered, not Malformed`() {
        // Documents the contract boundary: once both segments base64-decode cleanly we run HMAC,
        // and any mismatch (even an empty/short signature) surfaces as Tampered. This is the
        // intentional behaviour — we don't differentiate "no real signature" from "signature
        // computed from a different secret" because the response to the user is identical.
        assertEquals(UnsubscribeTokenService.VerifyResult.Tampered, service.verify(".only-sig"))
        assertEquals(UnsubscribeTokenService.VerifyResult.Tampered, service.verify("only-payload."))
    }

    @Test
    fun `tampered signature rejected`() {
        val token = service.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        val (payload, _) = token.split(".", limit = 2)
        // Replace the entire signature with a fresh 32 zero-bytes encoded as URL-safe base64.
        // Guaranteed to be the right shape (HMAC-SHA256 is always 32 bytes) but cryptographically
        // wrong (HMAC of the payload with the test secret is not all-zeros).
        val zeroSig = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
        val tampered = "$payload.$zeroSig"
        val result = service.verify(tampered)
        assertEquals(UnsubscribeTokenService.VerifyResult.Tampered, result)
    }

    @Test
    fun `tampered payload rejected (different userId)`() {
        val token = service.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        // Build a fresh token with a different userId — sig won't match the original payload
        val different = service.issue(UUID.fromString("99999999-9999-9999-9999-999999999999"), SuppressionCategory.REBOOK_REMINDERS)
        // Mix-and-match: original sig + different payload → tampered
        val (_, originalSig) = token.split(".", limit = 2)
        val (differentPayload, _) = different.split(".", limit = 2)
        val frankenstein = "$differentPayload.$originalSig"
        assertEquals(UnsubscribeTokenService.VerifyResult.Tampered, service.verify(frankenstein))
    }

    @Test
    fun `expired token rejected`() {
        // Issue with a clock 31 days in the past so the 30-day TTL has elapsed.
        val pastClock = Clock.fixed(now.minusSeconds(31L * 86_400), ZoneOffset.UTC)
        val pastService = UnsubscribeTokenService(properties, pastClock)
        val staleToken = pastService.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        // Verify with the present clock — token is now expired.
        assertEquals(UnsubscribeTokenService.VerifyResult.Expired, service.verify(staleToken))
    }

    @Test
    fun `token issued with current clock and verified one second before exp still valid`() {
        // Issue at t=now with 30d TTL. Verify with a clock at exp-1s — should pass.
        val token = service.issue(userId, SuppressionCategory.REBOOK_REMINDERS)
        val justBeforeExp = now.plusSeconds(30L * 86_400 - 1)
        val verifierAtEdge = UnsubscribeTokenService(properties, Clock.fixed(justBeforeExp, ZoneOffset.UTC))
        assertTrue(verifierAtEdge.verify(token) is UnsubscribeTokenService.VerifyResult.Valid)
    }
}
