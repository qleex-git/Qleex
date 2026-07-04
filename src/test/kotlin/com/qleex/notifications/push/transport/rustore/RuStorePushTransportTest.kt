package com.qleex.notifications.push.transport.rustore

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
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class RuStorePushTransportTest {
    private val objectMapper = ObjectMapper()

    private fun props() = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            rustore = WebPushProperties.RuStoreConfig(
                // surrounding whitespace verifies the Lockbox-paste trim
                enabled = true, projectId = "qleex-rustore", serviceToken = "  svc-token-123  ",
            ),
        ),
    )

    private fun transport(httpClient: HttpClient) =
        RuStorePushTransport(props(), RuStorePayloadMapper(objectMapper), httpClient)

    private fun endpoint(token: String = "rustore-device-token") = PushEndpoint(
        user = testUser(), platform = PushPlatform.ANDROID, provider = PushProvider.RUSTORE, endpoint = token,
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
    fun `supports only ANDROID + RUSTORE`() {
        val t = transport(mock())
        assertTrue(t.supports(PushPlatform.ANDROID, PushProvider.RUSTORE))
        assertFalse(t.supports(PushPlatform.ANDROID, PushProvider.FCM))
        assertFalse(t.supports(PushPlatform.IOS, PushProvider.RUSTORE))
    }

    @Test
    fun `200 is Success`() {
        assertTrue(transport(clientReturning(200)).send(endpoint(), payload(), 3600) is PushTransportResult.Success)
    }

    @Test
    fun `404 marks INVALID_RECIPIENT (prunes the token)`() {
        val result = transport(clientReturning(404)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as PushTransportResult.Failed).failureClass)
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
    fun `401 bad service token is PERMANENT`() {
        val result = transport(clientReturning(401)).send(endpoint(), payload(), 3600)
        assertEquals(FailureClass.PERMANENT, (result as PushTransportResult.Failed).failureClass)
    }

    @Test
    fun `builds a POST to the vkpns project endpoint with the trimmed bearer service token`() {
        val client = clientReturning(200)
        transport(client).send(endpoint(), payload(), 3600)

        val captor = argumentCaptor<HttpRequest>()
        verify(client).send(captor.capture(), any<HttpResponse.BodyHandler<String>>())
        val req = captor.firstValue
        assertEquals("https://vkpns.rustore.ru/v1/projects/qleex-rustore/messages:send", req.uri().toString())
        assertEquals("Bearer svc-token-123", req.headers().firstValue("Authorization").get())
        assertEquals("application/json", req.headers().firstValue("Content-Type").get())
    }
}
