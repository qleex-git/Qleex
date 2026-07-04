package com.qleex.notifications.push.transport.fcm

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jwt.SignedJWT
import com.qleex.notifications.push.WebPushProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.net.http.HttpClient
import java.net.http.HttpResponse
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

class FcmTokenProviderTest {
    private val clock = Clock.fixed(Instant.parse("2026-07-04T10:00:00Z"), ZoneId.of("UTC"))
    private val objectMapper = ObjectMapper()

    private fun rsaKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun pem(kp: KeyPair): String =
        "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) +
            "\n-----END PRIVATE KEY-----"

    private fun props(kp: KeyPair) = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            fcm = WebPushProperties.FcmConfig(
                enabled = true,
                projectId = "qleex-proj",
                clientEmail = "sa@qleex.iam.gserviceaccount.com",
                privateKey = pem(kp),
            ),
        ),
    )

    private fun tokenResponse(): HttpResponse<String> {
        val r = mock<HttpResponse<String>>()
        whenever(r.statusCode()).thenReturn(200)
        whenever(r.body()).thenReturn("""{"access_token":"ya29.token","expires_in":3599,"token_type":"Bearer"}""")
        return r
    }

    @Test
    fun `builds a verifiable RS256 assertion with the SA issuer, aud and scope`() {
        val kp = rsaKeyPair()
        val provider = FcmTokenProvider(props(kp), mock(), objectMapper, clock)

        val jwt = SignedJWT.parse(provider.buildAssertion())

        assertTrue(jwt.verify(RSASSAVerifier(kp.public as RSAPublicKey)), "assertion signature must verify")
        assertEquals(JWSAlgorithm.RS256, jwt.header.algorithm)
        assertEquals("sa@qleex.iam.gserviceaccount.com", jwt.jwtClaimsSet.issuer)
        assertEquals(listOf("https://oauth2.googleapis.com/token"), jwt.jwtClaimsSet.audience)
        assertEquals("https://www.googleapis.com/auth/firebase.messaging", jwt.jwtClaimsSet.getStringClaim("scope"))
    }

    @Test
    fun `exchanges the assertion for an access token`() {
        // Build the response mock first — evaluating it inside thenReturn(...) would nest stubbing.
        val response = tokenResponse()
        val httpClient = mock<HttpClient>()
        whenever(httpClient.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)
        val provider = FcmTokenProvider(props(rsaKeyPair()), httpClient, objectMapper, clock)

        assertEquals("ya29.token", provider.accessToken())
    }

    @Test
    fun `caches the access token, exchanging only once`() {
        val response = tokenResponse()
        val httpClient = mock<HttpClient>()
        whenever(httpClient.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)
        val provider = FcmTokenProvider(props(rsaKeyPair()), httpClient, objectMapper, clock)

        provider.accessToken()
        provider.accessToken()

        verify(httpClient, times(1)).send(any(), any<HttpResponse.BodyHandler<String>>())
    }
}
