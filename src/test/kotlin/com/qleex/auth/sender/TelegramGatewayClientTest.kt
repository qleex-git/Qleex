package com.qleex.auth.sender

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.*
import org.springframework.test.web.client.response.MockRestResponseCreators.*
import org.springframework.web.client.RestClient

class TelegramGatewayClientTest {

    private lateinit var server: MockRestServiceServer
    private lateinit var client: TelegramGatewayClient
    private lateinit var meterRegistry: SimpleMeterRegistry

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        val props = SenderProperties(
            telegramGateway = SenderProperties.TelegramGatewayProps(
                enabled = true,
                token = "test-token",
                baseUrl = "https://gatewayapi.telegram.org",
                ttlSeconds = 300,
                callbackUrl = "",
            ),
        )

        val builder = RestClient.builder()
            .baseUrl("https://gatewayapi.telegram.org")
            .defaultHeader("Authorization", "Bearer test-token")
        server = MockRestServiceServer.bindTo(builder).build()

        // Use reflection to inject the RestClient built with mock server
        client = TelegramGatewayClient(props, meterRegistry)
        val field = TelegramGatewayClient::class.java.getDeclaredField("restClient")
        field.isAccessible = true
        field.set(client, builder.build())
    }

    @Test
    fun `send success parses requestId`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-123","phone_number":"+79991234567"}}""",
                MediaType.APPLICATION_JSON,
            ))

        val result = client.sendVerificationMessage("+79991234567", "123456")

        assertEquals("req-123", result.requestId)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "sent").count())
        server.verify()
    }

    @Test
    fun `send fail with ok false throws SenderException`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withSuccess(
                """{"ok":false,"error":"PHONE_NOT_FOUND"}""",
                MediaType.APPLICATION_JSON,
            ))

        val ex = assertThrows(SenderException::class.java) {
            client.sendVerificationMessage("+79991234567", "123456")
        }
        assertEquals("tg_gateway", ex.provider)
        assertTrue(ex.message!!.contains("PHONE_NOT_FOUND"))
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").count())
    }

    @Test
    fun `send fail with HTTP error throws SenderException`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withServerError())

        val ex = assertThrows(SenderException::class.java) {
            client.sendVerificationMessage("+79991234567", "123456")
        }
        assertEquals("tg_gateway", ex.provider)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").count())
    }

    @Test
    fun `checkDeliveryStatus success returns status string`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/checkVerificationStatus"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-123","delivery_status":{"status":"delivered"}}}""",
                MediaType.APPLICATION_JSON,
            ))

        val status = client.checkDeliveryStatus("req-123")

        assertEquals("delivered", status)
    }

    @Test
    fun `checkDeliveryStatus fail returns unknown`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/checkVerificationStatus"))
            .andRespond(withServerError())

        val status = client.checkDeliveryStatus("req-123")

        assertEquals("unknown", status)
    }

    @Test
    fun `metrics increment on send`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-456"}}""",
                MediaType.APPLICATION_JSON,
            ))

        client.sendVerificationMessage("+79991234567", "654321")

        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "sent").count())
        assertEquals(0.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").count())
    }
}
