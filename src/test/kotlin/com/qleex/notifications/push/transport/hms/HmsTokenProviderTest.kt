package com.qleex.notifications.push.transport.hms

import com.qleex.notifications.push.WebPushProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class HmsTokenProviderTest {
    private val clock = Clock.fixed(Instant.parse("2026-07-04T10:00:00Z"), ZoneId.of("UTC"))
    private val objectMapper = ObjectMapper()

    private fun props() = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            hms = WebPushProperties.HmsConfig(
                enabled = true, projectId = "qleex-hms", appId = "app-123", appSecret = "secret-456",
            ),
        ),
    )

    private fun tokenResponse(): HttpResponse<String> {
        val r = mock<HttpResponse<String>>()
        whenever(r.statusCode()).thenReturn(200)
        whenever(r.body()).thenReturn("""{"access_token":"hms.token","expires_in":3600,"token_type":"Bearer"}""")
        return r
    }

    @Test
    fun `builds a client-credentials form with app id and secret`() {
        val form = HmsTokenProvider(props(), mock(), objectMapper, clock).buildForm()
        assertTrue(form.contains("grant_type=client_credentials"), form)
        assertTrue(form.contains("client_id=app-123"), form)
        assertTrue(form.contains("client_secret=secret-456"), form)
    }

    @Test
    fun `exchanges credentials for an access token`() {
        val response = tokenResponse()
        val httpClient = mock<HttpClient>()
        whenever(httpClient.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)

        assertEquals("hms.token", HmsTokenProvider(props(), httpClient, objectMapper, clock).accessToken())
    }

    @Test
    fun `caches the access token, exchanging only once`() {
        val response = tokenResponse()
        val httpClient = mock<HttpClient>()
        whenever(httpClient.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)
        val provider = HmsTokenProvider(props(), httpClient, objectMapper, clock)

        provider.accessToken()
        provider.accessToken()

        verify(httpClient, times(1)).send(any(), any<HttpResponse.BodyHandler<String>>())
    }

    @Test
    fun `invalidate forces a fresh exchange on the next call`() {
        val response = tokenResponse()
        val httpClient = mock<HttpClient>()
        whenever(httpClient.send(any(), any<HttpResponse.BodyHandler<String>>())).thenReturn(response)
        val provider = HmsTokenProvider(props(), httpClient, objectMapper, clock)

        provider.accessToken()
        provider.invalidate()
        provider.accessToken()

        verify(httpClient, times(2)).send(any(), any<HttpResponse.BodyHandler<String>>())
    }

    @Test
    fun `validate rejects a blank projectId`() {
        val props = WebPushProperties(
            native = WebPushProperties.NativeConfig(
                hms = WebPushProperties.HmsConfig(
                    enabled = true, projectId = "", appId = "app-123", appSecret = "secret-456",
                ),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            HmsTokenProvider(props, mock(), objectMapper, clock).validate()
        }
    }
}
