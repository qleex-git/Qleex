package com.qleex.notifications.push.transport

import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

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
        transport = WebPushTransport(properties)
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

    @Test
    fun `supports WEB platform`() {
        assertTrue(transport.supports(PushPlatform.WEB))
    }

    @Test
    fun `does not support non-WEB platforms`() {
        assertFalse(transport.supports(PushPlatform.IOS))
        assertFalse(transport.supports(PushPlatform.ANDROID))
    }

    @Test
    fun `send returns PERMANENT failure when p256dh is missing`() {
        val result = transport.send(endpoint(p256dh = null), payload = "{}", ttlSeconds = 60)

        assertTrue(result is PushTransportResult.Failed)
        result as PushTransportResult.Failed
        assertEquals(FailureClass.PERMANENT, result.failureClass)
        assertTrue(result.message.contains("p256dh"))
    }

    @Test
    fun `send returns PERMANENT failure when authSecret is missing`() {
        val result = transport.send(endpoint(auth = null), payload = "{}", ttlSeconds = 60)

        assertTrue(result is PushTransportResult.Failed)
        result as PushTransportResult.Failed
        assertEquals(FailureClass.PERMANENT, result.failureClass)
        assertTrue(result.message.contains("auth"))
    }
}
