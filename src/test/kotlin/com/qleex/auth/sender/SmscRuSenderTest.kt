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

class SmscRuSenderTest {

    private lateinit var server: MockRestServiceServer
    private lateinit var sender: SmscRuSender
    private lateinit var meterRegistry: SimpleMeterRegistry

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        val props = SenderProperties(
            smscRu = SenderProperties.SmscRuProps(
                enabled = true,
                apikey = "test-apikey",
                sender = "Qleex",
                baseUrl = "https://smsc.ru",
            ),
        )

        val builder = RestClient.builder().baseUrl("https://smsc.ru")
        server = MockRestServiceServer.bindTo(builder).build()

        val apiMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(meterRegistry)
        sender = SmscRuSender(props, meterRegistry, apiMetrics)
        // Replace the internally-built RestClient with one bound to the
        // MockRestServiceServer so we can assert HTTP interactions without
        // hitting the real smsc.ru endpoint.
        val field = SmscRuSender::class.java.getDeclaredField("restClient")
        field.isAccessible = true
        field.set(sender, builder.build())
    }

    @Test
    fun `send success returns id`() {
        server.expect(requestTo(containsString("/rest/send/")))
            .andExpect(method(HttpMethod.POST))
            .andRespond(
                withSuccess(
                    """{"id":12345,"cnt":1,"cost":"5.70","balance":"19994.30"}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        sender.sendSms("+79991234567", "Qleex: код 123456")

        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "sent").count())
        server.verify()
    }

    @Test
    fun `send fail with error_code 1 invalid auth`() {
        server.expect(requestTo(containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"invalid login or password","error_code":1}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("smsc_ru", ex.provider)
        assertEquals("1", ex.errorCode)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").count())
    }

    @Test
    fun `send fail with error_code 5 balance exhausted`() {
        server.expect(requestTo(containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"insufficient balance","error_code":5}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("5", ex.errorCode)
    }

    @Test
    fun `send fail when response has no id and no error`() {
        // Defensive: if smsc.ru ever returns 200 with an unexpected body
        // shape, treat it as a failure rather than silently logging "sent".
        server.expect(requestTo(containsString("/rest/send/")))
            .andRespond(withSuccess("""{}""", MediaType.APPLICATION_JSON))

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("smsc_ru", ex.provider)
    }

    @Test
    fun `network error throws SenderException`() {
        server.expect(requestTo(containsString("/rest/send/")))
            .andRespond(withServerError())

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("smsc_ru", ex.provider)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").count())
    }

    @Test
    fun `metrics track failed sends`() {
        server.expect(requestTo(containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"phone format","error_code":2}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }

        assertEquals(0.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "sent").count())
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").count())
    }
}
