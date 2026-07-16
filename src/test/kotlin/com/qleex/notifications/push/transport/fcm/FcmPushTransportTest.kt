package com.qleex.notifications.push.transport.fcm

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

class FcmPushTransportTest {
    private val objectMapper = ObjectMapper()

    private fun props() = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            fcm = WebPushProperties.FcmConfig(
                enabled = true, projectId = "qleex-proj", clientEmail = "sa@x", privateKey = "",
            ),
        ),
    )

    private fun tokenProvider(token: String = "ya29.test"): FcmTokenProvider {
        val tp = mock<FcmTokenProvider>()
        whenever(tp.accessToken()).thenReturn(token)
        return tp
    }

    private fun transport(httpClient: HttpClient, tokenProvider: FcmTokenProvider = tokenProvider()): FcmPushTransport =
        FcmPushTransport(props(), tokenProvider, FcmPayloadMapper(objectMapper), httpClient)

    private fun endpoint(token: String = "fcm-device-token") = PushEndpoint(
        user = testUser(), platform = PushPlatform.ANDROID, provider = PushProvider.FCM, endpoint = token,
    )

    private fun payload() = PushPayload(
        title = "T", body = "B", collapseKey = "booking-1",
        navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/b"),
    )

    private fun clientReturning(status: Int): HttpClient {
        val response = mock<HttpResponse<String>>()
        whenever(response.statusCode()).thenReturn(status)
        val client = mock<HttpClient>()
        whenever(client.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)
        return client
    }

    @Test
    fun `supports only ANDROID + FCM`() {
        val t = transport(mock())
        assertTrue(t.supports(PushPlatform.ANDROID, PushProvider.FCM))
        assertFalse(t.supports(PushPlatform.ANDROID, PushProvider.RUSTORE))
        assertFalse(t.supports(PushPlatform.IOS, PushProvider.FCM))
    }

    @Test
    fun `200 is Success`() {
        assertTrue(transport(clientReturning(200)).send(endpoint(), payload(), 3600) is PushTransportResult.Success)
    }

    @Test
    fun `404 UNREGISTERED marks INVALID_RECIPIENT (prunes the token)`() {
        val result = transport(clientReturning(404)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `400 INVALID_ARGUMENT is PERMANENT (not pruned - may be payload)`() {
        val result = transport(clientReturning(400)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.PERMANENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `401 oauth error is TRANSIENT (not a device problem)`() {
        val result = transport(clientReturning(401)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `401 invalidates the cached token so the next push re-exchanges`() {
        val tp = tokenProvider("ya29.stale")
        transport(clientReturning(401), tp).send(endpoint(), payload(), 3600)
        verify(tp).invalidate()
    }

    @Test
    fun `a 200 send does not invalidate the token`() {
        val tp = tokenProvider("ya29.good")
        transport(clientReturning(200), tp).send(endpoint(), payload(), 3600)
        verify(tp, never()).invalidate()
    }

    @Test
    fun `429 is RATE_LIMITED`() {
        val result = transport(clientReturning(429)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.RATE_LIMITED, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `503 is TRANSIENT`() {
        val result = transport(clientReturning(503)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `a token-acquisition failure is TRANSIENT and never hits the send endpoint`() {
        val failing = mock<FcmTokenProvider>()
        whenever(failing.accessToken()).thenThrow(RuntimeException("token endpoint unreachable"))
        val client = mock<HttpClient>()

        val result = transport(client, failing).send(endpoint(), payload(), 3600)

        assertEquals(FailureClass.TRANSIENT, (result as PushTransportResult.Failed).failureClass)
        verify(client, never()).send(any(), any<HttpResponse.BodyHandler<String>>())
    }

    @Test
    fun `builds a POST to the project send endpoint with a bearer token`() {
        val client = clientReturning(200)
        transport(client, tokenProvider("ya29.abc")).send(endpoint("dtoken"), payload(), 3600)

        val captor = argumentCaptor<HttpRequest>()
        verify(client).send(captor.capture(), any<HttpResponse.BodyHandler<String>>())
        val req = captor.firstValue
        assertEquals("https://fcm.googleapis.com/v1/projects/qleex-proj/messages:send", req.uri().toString())
        assertEquals("Bearer ya29.abc", req.headers().firstValue("Authorization").get())
        assertEquals("application/json", req.headers().firstValue("Content-Type").get())
    }
}
