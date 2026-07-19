package com.qleex.notifications.push.transport.apns

import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.transport.PushTransportResult
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

class ApnsPushTransportTest {
    private val clock = Clock.fixed(Instant.parse("2026-07-04T10:00:00Z"), ZoneId.of("UTC"))
    private val objectMapper = ObjectMapper()

    private fun props(useSandbox: Boolean = true): WebPushProperties {
        val kp = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        val pem = "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) +
            "\n-----END PRIVATE KEY-----"
        return WebPushProperties(
            native = WebPushProperties.NativeConfig(
                apns = WebPushProperties.ApnsConfig(
                    enabled = true, teamId = "TEAM", keyId = "KEY",
                    bundleId = "com.qleex.ios", privateKey = pem, useSandbox = useSandbox,
                ),
            ),
        )
    }

    private fun transport(httpClient: HttpClient, p: WebPushProperties = props()): ApnsPushTransport =
        ApnsPushTransport(p, ApnsTokenProvider(p, clock), ApnsPayloadMapper(objectMapper), httpClient, objectMapper, clock)

    private fun endpoint(token: String = "device-token-abc") = PushEndpoint(
        user = testUser(), platform = PushPlatform.IOS, provider = PushProvider.APNS, endpoint = token,
    )

    private fun payload() = PushPayload(
        title = "T", body = "B", collapseKey = "booking-1",
        navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/b"),
    )

    private fun clientReturning(status: Int, body: String = ""): HttpClient {
        val response = mock<HttpResponse<String>>()
        whenever(response.statusCode()).thenReturn(status)
        whenever(response.body()).thenReturn(body)
        val client = mock<HttpClient>()
        whenever(client.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)
        return client
    }

    @Test
    fun `supports only IOS + APNS`() {
        val t = transport(mock())
        assertTrue(t.supports(PushPlatform.IOS, PushProvider.APNS))
        assertFalse(t.supports(PushPlatform.ANDROID, PushProvider.APNS))
        assertFalse(t.supports(PushPlatform.IOS, PushProvider.FCM))
        assertFalse(t.supports(PushPlatform.WEB, PushProvider.WEB_PUSH))
    }

    @Test
    fun `200 is Success`() {
        assertTrue(transport(clientReturning(200)).send(endpoint(), payload(), 3600) is PushTransportResult.Success)
    }

    @Test
    fun `410 Unregistered marks INVALID_RECIPIENT (prunes the token)`() {
        val result = transport(clientReturning(410, """{"reason":"Unregistered"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `400 BadDeviceToken marks INVALID_RECIPIENT`() {
        val result = transport(clientReturning(400, """{"reason":"BadDeviceToken"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `429 is RATE_LIMITED`() {
        val result = transport(clientReturning(429, """{"reason":"TooManyRequests"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.RATE_LIMITED, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `503 is TRANSIENT`() {
        val result = transport(clientReturning(503)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `403 InvalidProviderToken is PERMANENT`() {
        val result = transport(clientReturning(403, """{"reason":"InvalidProviderToken"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.PERMANENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `403 ExpiredProviderToken is TRANSIENT (stale JWT, not a device problem)`() {
        val result = transport(clientReturning(403, """{"reason":"ExpiredProviderToken"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `builds an HTTP-2 request to the sandbox device path with APNs headers`() {
        val client = clientReturning(200)
        transport(client).send(endpoint("dtoken42"), payload(), 3600)

        val captor = argumentCaptor<HttpRequest>()
        verify(client).send(captor.capture(), any<HttpResponse.BodyHandler<String>>())
        val req = captor.firstValue
        assertEquals("https://api.sandbox.push.apple.com/3/device/dtoken42", req.uri().toString())
        assertEquals(HttpClient.Version.HTTP_2, req.version().get())
        assertEquals("alert", req.headers().firstValue("apns-push-type").get())
        assertEquals("com.qleex.ios", req.headers().firstValue("apns-topic").get())
        assertEquals("booking-1", req.headers().firstValue("apns-collapse-id").get())
        assertTrue(req.headers().firstValue("authorization").get().startsWith("bearer "))
    }

    @Test
    fun `oversized payload is PERMANENT and never hits the network`() {
        val client = mock<HttpClient>()
        val huge = "x".repeat(5000)
        val result = transport(client).send(
            endpoint(),
            PushPayload(
                title = huge, body = huge, collapseKey = "c",
                navigation = PushNavigation(entityType = "B", entityId = null, webUrl = "/x"),
            ),
            3600,
        )
        assertEquals(FailureClass.PERMANENT, (result as PushTransportResult.Failed).failureClass)
        verify(client, never()).send(any(), any<HttpResponse.BodyHandler<String>>())
    }

    @Test
    fun `a malformed p8 key yields PERMANENT without crashing or a network call`() {
        val badProps = WebPushProperties(
            native = WebPushProperties.NativeConfig(
                apns = WebPushProperties.ApnsConfig(
                    enabled = true, teamId = "T", keyId = "K", bundleId = "com.qleex.ios",
                    privateKey = "-----BEGIN PRIVATE KEY-----\nnotbase64!!!\n-----END PRIVATE KEY-----",
                ),
            ),
        )
        val client = mock<HttpClient>()
        val result = transport(client, badProps).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.PERMANENT, (result as PushTransportResult.Failed).failureClass)
        verify(client, never()).send(any(), any<HttpResponse.BodyHandler<String>>())
    }
}
