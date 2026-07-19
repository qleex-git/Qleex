package com.qleex.notifications.push.transport

import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.VapidKeyService
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.WebPushPayloadMapper
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper

class WebPushTransportTest {

    private lateinit var properties: WebPushProperties
    private lateinit var transport: WebPushTransport

    private val user = testUser()

    @BeforeEach
    fun setUp() {
        properties = WebPushProperties(
            enabled = true,
            web = WebPushProperties.WebConfig(
                enabled = true,
                publicKey = "",
                privateKey = "",
                subject = "mailto:test@qleex.com",
            ),
        )
        transport = WebPushTransport(VapidKeyService(properties), properties, WebPushPayloadMapper(ObjectMapper()))
    }

    private fun endpoint(p256dh: String? = "p256", auth: String? = "secret"): PushEndpoint =
        PushEndpoint(
            user = user,
            platform = PushPlatform.WEB,
            provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/123",
            p256dh = p256dh,
            authSecret = auth,
        )

    private fun samplePayload() = PushPayload(
        title = "t",
        body = "b",
        collapseKey = "c",
        navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/x"),
    )

    @Test
    fun `supports WEB platform with WEB_PUSH provider`() {
        assertTrue(transport.supports(PushPlatform.WEB, PushProvider.WEB_PUSH))
    }

    @Test
    fun `does not support non-WEB platforms or non-WEB_PUSH providers`() {
        assertFalse(transport.supports(PushPlatform.WEB, PushProvider.APNS))
        assertFalse(transport.supports(PushPlatform.IOS, PushProvider.APNS))
        assertFalse(transport.supports(PushPlatform.ANDROID, PushProvider.FCM))
    }

    @Test
    fun `send returns PERMANENT failure when p256dh is missing`() {
        val result = transport.send(endpoint(p256dh = null), payload = samplePayload(), ttlSeconds = 60)

        assertTrue(result is PushTransportResult.Failed)
        result as PushTransportResult.Failed
        assertEquals(FailureClass.PERMANENT, result.failureClass)
        assertTrue(result.message.contains("p256dh"))
    }

    @Test
    fun `send returns PERMANENT failure when authSecret is missing`() {
        val result = transport.send(endpoint(auth = null), payload = samplePayload(), ttlSeconds = 60)

        assertTrue(result is PushTransportResult.Failed)
        result as PushTransportResult.Failed
        assertEquals(FailureClass.PERMANENT, result.failureClass)
        assertTrue(result.message.contains("auth"))
    }
}
