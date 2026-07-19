package com.qleex.notifications.push.transport.apns

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jwt.SignedJWT
import com.qleex.notifications.push.WebPushProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.Date

class ApnsTokenProviderTest {
    private val instant = Instant.parse("2026-07-04T10:00:00Z")
    private val clock = Clock.fixed(instant, ZoneId.of("UTC"))

    private fun ecKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()

    private fun pem(kp: KeyPair): String =
        "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) +
            "\n-----END PRIVATE KEY-----"

    private fun props(kp: KeyPair) = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            apns = WebPushProperties.ApnsConfig(
                enabled = true,
                teamId = "TEAM123456",
                keyId = "KEY7890",
                bundleId = "com.qleex.ios",
                privateKey = pem(kp),
            ),
        ),
    )

    @Test
    fun `produces a verifiable ES256 JWT with the expected header and claims`() {
        val kp = ecKeyPair()
        val provider = ApnsTokenProvider(props(kp), clock)

        val jwt = SignedJWT.parse(provider.token())

        assertTrue(jwt.verify(ECDSAVerifier(kp.public as ECPublicKey)), "JWT signature must verify")
        assertEquals(JWSAlgorithm.ES256, jwt.header.algorithm)
        assertEquals("KEY7890", jwt.header.keyID)
        assertEquals("TEAM123456", jwt.jwtClaimsSet.issuer)
        assertEquals(Date.from(instant), jwt.jwtClaimsSet.issueTime)
    }

    @Test
    fun `caches the token within the refresh window`() {
        // ECDSA signatures are randomised, so two independent signs of the same claims would
        // differ — equal tokens can only mean the cached one was returned.
        val provider = ApnsTokenProvider(props(ecKeyPair()), clock)
        assertEquals(provider.token(), provider.token())
    }
}
