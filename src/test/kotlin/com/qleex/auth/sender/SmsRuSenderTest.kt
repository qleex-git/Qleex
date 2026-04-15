package com.qleex.auth.sender

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.*
import org.springframework.test.web.client.response.MockRestResponseCreators.*
import org.springframework.web.client.RestClient

class SmsRuSenderTest {

    private lateinit var server: MockRestServiceServer
    private lateinit var sender: SmsRuSender
    private lateinit var meterRegistry: SimpleMeterRegistry

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        val props = SenderProperties(
            smsRu = SenderProperties.SmsRuProps(
                enabled = true,
                apiId = "test-api-id",
                baseUrl = "https://sms.ru",
            ),
        )

        val builder = RestClient.builder().baseUrl("https://sms.ru")
        server = MockRestServiceServer.bindTo(builder).build()

        val apiMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(meterRegistry)
        sender = SmsRuSender(props, meterRegistry, apiMetrics)
        val field = SmsRuSender::class.java.getDeclaredField("restClient")
        field.isAccessible = true
        field.set(sender, builder.build())
    }

    @Test
    fun `send success with status 100`() {
        server.expect(requestTo(containsString("/sms/send")))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess("""{"status":"OK","status_code":100}""", MediaType.APPLICATION_JSON))

        sender.sendSms("+79991234567", "Qleex: код 123456")

        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "sent").count())
        server.verify()
    }

    @Test
    fun `send fail with status 200 invalid API ID`() {
        server.expect(requestTo(containsString("/sms/send")))
            .andRespond(withSuccess("""{"status":"ERROR","status_code":200}""", MediaType.APPLICATION_JSON))

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("sms_ru", ex.provider)
        assertEquals("200", ex.errorCode)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "failed").count())
    }

    @Test
    fun `send fail with status 201 insufficient balance`() {
        server.expect(requestTo(containsString("/sms/send")))
            .andRespond(withSuccess("""{"status":"ERROR","status_code":201}""", MediaType.APPLICATION_JSON))

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("201", ex.errorCode)
    }

    @Test
    fun `network error throws SenderException`() {
        server.expect(requestTo(containsString("/sms/send")))
            .andRespond(withServerError())

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("sms_ru", ex.provider)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "failed").count())
    }

    @Test
    fun `metrics track failed sends`() {
        server.expect(requestTo(containsString("/sms/send")))
            .andRespond(withSuccess("""{"status":"ERROR","status_code":200}""", MediaType.APPLICATION_JSON))

        assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }

        assertEquals(0.0, meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "sent").count())
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "failed").count())
    }
}
