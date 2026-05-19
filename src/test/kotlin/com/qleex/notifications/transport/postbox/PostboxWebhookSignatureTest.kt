package com.qleex.notifications.transport.postbox

import com.qleex.notifications.transport.postbox.PostboxWebhookSignatureVerifier.VerifyResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pin the HMAC + replay-window contract for the Postbox webhook bridge (invariant 2 of the
 * email plan). Each failure mode returns a distinct VerifyResult so the controller can map to
 * 401 (no body) and the metrics layer can surface the reason without leaking on the wire.
 */
class PostboxWebhookSignatureTest {

    private val secret = "test-webhook-secret-min-32-bytes-base64-please"
    private val now: Instant = Instant.parse("2026-05-09T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val properties = PostboxProperties(
        webhookSecret = secret,
        accessKey = "x",
        secretKey = "y",
    )
    private val verifier = PostboxWebhookSignatureVerifier(properties, clock)

    private val body = """{"providerMessageId":"abc","eventType":"Bounce","occurredAt":"2026-05-09T12:00:00Z"}""".toByteArray()

    @Test
    fun `valid signature within replay window passes`() {
        val t = now.epochSecond
        val sig = sign("$t.${String(body)}", secret)
        val result = verifier.verify("t=$t,v1=$sig", body)
        assertTrue(result is VerifyResult.Valid, "expected Valid, got $result")
    }

    @Test
    fun `missing header rejected`() {
        assertEquals(VerifyResult.MissingHeader, verifier.verify(null, body))
        assertEquals(VerifyResult.MissingHeader, verifier.verify("", body))
    }

    @Test
    fun `malformed header — no t or v1 — rejected`() {
        assertEquals(VerifyResult.MalformedHeader, verifier.verify("garbage", body))
        assertEquals(VerifyResult.MalformedHeader, verifier.verify("t=", body))
        assertEquals(VerifyResult.MalformedHeader, verifier.verify("v1=abc", body))
        assertEquals(VerifyResult.MalformedHeader, verifier.verify("t=notanumber,v1=abc", body))
    }

    @Test
    fun `signature with wrong secret rejected as mismatch`() {
        val t = now.epochSecond
        val sig = sign("$t.${String(body)}", "wrong-secret")
        assertEquals(VerifyResult.SignatureMismatch, verifier.verify("t=$t,v1=$sig", body))
    }

    @Test
    fun `tampered body rejected as mismatch`() {
        val t = now.epochSecond
        val sig = sign("$t.${String(body)}", secret)
        val tamperedBody = """{"providerMessageId":"DIFFERENT"}""".toByteArray()
        assertEquals(VerifyResult.SignatureMismatch, verifier.verify("t=$t,v1=$sig", tamperedBody))
    }

    // Replay window is ±300 s (REPLAY_WINDOW_SECONDS). 360 s = 60 s past the bound;
    // 240 s = 60 s inside. Boundary kept off the exact 300 s edge so an off-by-one
    // (`>` vs `>=`) flip in the verifier would fail one of these two cases.
    @Test
    fun `signature 6 minutes old (360s, 60s past 300s bound) rejected as replay-window-exceeded`() {
        val t = now.minusSeconds(360).epochSecond
        val sig = sign("$t.${String(body)}", secret)
        assertEquals(VerifyResult.ReplayWindowExceeded, verifier.verify("t=$t,v1=$sig", body))
    }

    @Test
    fun `signature 6 minutes in the future (360s, 60s past 300s bound) rejected as replay-window-exceeded`() {
        val t = now.plusSeconds(360).epochSecond
        val sig = sign("$t.${String(body)}", secret)
        assertEquals(VerifyResult.ReplayWindowExceeded, verifier.verify("t=$t,v1=$sig", body))
    }

    @Test
    fun `signature 4 minutes off (240s, 60s inside 300s bound) accepted — within replay window`() {
        val t = now.minusSeconds(240).epochSecond
        val sig = sign("$t.${String(body)}", secret)
        assertTrue(verifier.verify("t=$t,v1=$sig", body) is VerifyResult.Valid)
    }

    @Test
    fun `blank webhook secret returns MisconfiguredSecret`() {
        val brokenProps = PostboxProperties(webhookSecret = "", accessKey = "x", secretKey = "y")
        val brokenVerifier = PostboxWebhookSignatureVerifier(brokenProps, clock)
        val t = now.epochSecond
        assertEquals(VerifyResult.MisconfiguredSecret, brokenVerifier.verify("t=$t,v1=abc", body))
    }

    private fun sign(payload: String, key: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
