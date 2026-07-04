package com.qleex.notifications.push.transport.hms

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

class HmsPushTransportTest {
    private val objectMapper = ObjectMapper()

    private fun props() = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            hms = WebPushProperties.HmsConfig(
                enabled = true, projectId = "qleex-hms", appId = "app-123", appSecret = "s",
            ),
        ),
    )

    private fun tokenProvider(token: String = "hms.token"): HmsTokenProvider {
        val tp = mock<HmsTokenProvider>()
        whenever(tp.accessToken()).thenReturn(token)
        return tp
    }

    private fun transport(httpClient: HttpClient, tokenProvider: HmsTokenProvider = tokenProvider()): HmsPushTransport =
        HmsPushTransport(props(), tokenProvider, HmsPayloadMapper(objectMapper), httpClient, objectMapper)

    private fun endpoint(token: String = "hms-device-token") = PushEndpoint(
        user = testUser(), platform = PushPlatform.ANDROID, provider = PushProvider.HMS, endpoint = token,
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
    fun `supports only ANDROID + HMS`() {
        val t = transport(mock())
        assertTrue(t.supports(PushPlatform.ANDROID, PushProvider.HMS))
        assertFalse(t.supports(PushPlatform.ANDROID, PushProvider.FCM))
        assertFalse(t.supports(PushPlatform.IOS, PushProvider.HMS))
    }

    @Test
    fun `code 80000000 is Success`() {
        val result = transport(clientReturning(200, """{"code":"80000000","msg":"Success"}""")).send(endpoint(), payload(), 3600)
        assertTrue(result is PushTransportResult.Success)
    }

    @Test
    fun `code 80300007 invalid token marks INVALID_RECIPIENT`() {
        val result = transport(clientReturning(200, """{"code":"80300007","msg":"Invalid token"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `code 80100000 partial-failure marks INVALID_RECIPIENT for the single token`() {
        val result = transport(clientReturning(200, """{"code":"80100000"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `code 80200003 oauth-expired is TRANSIENT`() {
        val result = transport(clientReturning(200, """{"code":"80200003"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `code 80100003 bad structure is PERMANENT`() {
        val result = transport(clientReturning(200, """{"code":"80100003"}""")).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.PERMANENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `HTTP 503 is TRANSIENT`() {
        val result = transport(clientReturning(503)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `HTTP 401 oauth error is TRANSIENT (not a device problem)`() {
        val result = transport(clientReturning(401)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `a token-acquisition failure is TRANSIENT and never hits the send endpoint`() {
        val failing = mock<HmsTokenProvider>()
        whenever(failing.accessToken()).thenThrow(RuntimeException("oauth down"))
        val client = mock<HttpClient>()

        val result = transport(client, failing).send(endpoint(), payload(), 3600)

        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
        verify(client, never()).send(any(), any<HttpResponse.BodyHandler<String>>())
    }

    @Test
    fun `builds a POST to the push-api project endpoint with a bearer token`() {
        val client = clientReturning(200, """{"code":"80000000"}""")
        transport(client, tokenProvider("hms.abc")).send(endpoint(), payload(), 3600)

        val captor = argumentCaptor<HttpRequest>()
        verify(client).send(captor.capture(), any<HttpResponse.BodyHandler<String>>())
        val req = captor.firstValue
        assertEquals("https://push-api.cloud.huawei.com/v2/qleex-hms/messages:send", req.uri().toString())
        assertEquals("Bearer hms.abc", req.headers().firstValue("Authorization").get())
    }
}
