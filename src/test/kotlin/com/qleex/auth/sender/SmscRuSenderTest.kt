package com.qleex.auth.sender

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.hamcrest.Matchers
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
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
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
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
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
    fun `send fail with error_code 5 invalid request data`() {
        // smsc.ru error_code 5 = "invalid request data" per the API docs;
        // earlier draft of this test mis-labelled it as "insufficient
        // balance" (sms.ru semantics, not applicable to smsc.ru's 1..9
        // single-digit code space).
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"invalid request data","error_code":5}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("5", ex.errorCode)
    }

    @Test
    fun `send fail with error_code 7 invalid phone`() {
        // Special-cased downstream by SmsDeliveryService.classifySmscRu
        // → FailureClass.INVALID_RECIPIENT. This test pins the wire shape
        // that the classifier depends on.
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"invalid phone","error_code":7}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("7", ex.errorCode)
    }

    @Test
    fun `send fail with error_code 9 concurrent throttle still throws`() {
        // smsc.ru returns error_code 9 when our concurrent-request rate exceeds
        // their per-account threshold. This is a genuine RATE_LIMITED signal the
        // notification path (SmsDeliveryService) must still see — so it must throw.
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"too many concurrent requests","error_code":9}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("9", ex.errorCode)
    }

    @Test
    fun `send with error_code 9 duplicate request is treated as delivered, not an error`() {
        // smsc.ru's anti-duplicate guard: error_code 9 with a "duplicate request"
        // message means an identical message was ALREADY accepted within the last
        // minute (i.e. the SMS is on its way). This only happens when a slow
        // response triggers a transport re-send of the same body. Throwing here
        // would turn a delivered OTP into a user-facing 500 → 409. Treat as success.
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andRespond(
                withSuccess(
                    """{"error":"duplicate request, wait a minute","error_code":9}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        // Must NOT throw.
        sender.sendSms("+79991234567", "Qleex: код 123456")

        assertEquals(
            1.0,
            meterRegistry.counter("otp.delivery.duplicate", "provider", "smsc_ru").count(),
        )
        // It was a delivery, not a failure — the "failed" counter must stay at zero.
        assertEquals(
            0.0,
            meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").count(),
        )
        server.verify()
    }

    @Test
    fun `send fail when response has no id and no error`() {
        // Defensive: if smsc.ru ever returns 200 with an unexpected body
        // shape, treat it as a failure rather than silently logging "sent".
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andRespond(withSuccess("""{}""", MediaType.APPLICATION_JSON))

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("smsc_ru", ex.provider)
    }

    @Test
    fun `network error throws SenderException`() {
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andRespond(withServerError())

        val ex = assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        assertEquals("smsc_ru", ex.provider)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").count())
    }

    @Test
    fun `apikey is trimmed before sending — guards Lockbox paste-with-newline`() {
        // Regression: a Lockbox secret pasted from a terminal sometimes
        // carries a trailing \n. Without trim, smsc.ru returns error_code
        // 1 forever and ops can't tell it's the newline.
        val noisyProps = SenderProperties(
            smscRu = SenderProperties.SmscRuProps(
                enabled = true,
                apikey = "  noisy-key\n",
                sender = " Qleex \n",
                baseUrl = "https://smsc.ru",
            ),
        )
        val builder = RestClient.builder().baseUrl("https://smsc.ru")
        val noisyServer = MockRestServiceServer.bindTo(builder).build()
        val noisyApiMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(SimpleMeterRegistry())
        val noisySender = SmscRuSender(noisyProps, SimpleMeterRegistry(), noisyApiMetrics)
        val field = SmscRuSender::class.java.getDeclaredField("restClient")
        field.isAccessible = true
        field.set(noisySender, builder.build())

        noisyServer.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.apikey").value("noisy-key"))
            .andExpect(jsonPath("$.sender").value("Qleex"))
            .andRespond(
                withSuccess(
                    """{"id":1,"cnt":1,"cost":"5.70","balance":"100"}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        noisySender.sendSms("+79991234567", "Qleex: код 123456")
        noisyServer.verify()
    }

    @Test
    fun `login plus psw used when login configured, apikey omitted (both trimmed)`() {
        // Verified-working auth path for the `qleex` account: when a login is
        // set, send login+psw (trimmed) and DO NOT send apikey, mirroring the
        // official smsc.ru client (empty login ⇒ apikey).
        val props = SenderProperties(
            smscRu = SenderProperties.SmscRuProps(
                enabled = true,
                login = " qleex \n",
                password = "  s3cret\n",
                apikey = "should-not-be-used",
                sender = "Qleex",
                baseUrl = "https://smsc.ru",
            ),
        )
        val builder = RestClient.builder().baseUrl("https://smsc.ru")
        val srv = MockRestServiceServer.bindTo(builder).build()
        val s = SmscRuSender(props, SimpleMeterRegistry(), com.qleex.analytics.telemetry.ExternalApiMetrics(SimpleMeterRegistry()))
        val field = SmscRuSender::class.java.getDeclaredField("restClient")
        field.isAccessible = true
        field.set(s, builder.build())

        srv.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.login").value("qleex"))
            .andExpect(jsonPath("$.psw").value("s3cret"))
            .andExpect(jsonPath("$.apikey").doesNotExist())
            .andRespond(withSuccess("""{"id":1,"cnt":1}""", MediaType.APPLICATION_JSON))

        s.sendSms("+79991234567", "Qleex: код 123456")
        srv.verify()
    }

    @Test
    fun `request body contains tracking id in Int32 range, OTP validity window and cost reporting param`() {
        // Phase 10 audit-2026-05-09 F3+F4:
        // valid="00:10" → HH:MM format, docs-verified: bare int = hours, not minutes.
        // cost=2 → returns cost+cnt+id in response; is NOT a price cap (docs-verified).
        // id → per-request tracking correlation tag, not a server-side idempotency key.
        //      smsc.ru documents id as Int32 (1..2147483647); raw epoch millis overflow that.
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.charset").value("utf-8"))
            .andExpect(jsonPath("$.valid").value("00:10"))
            .andExpect(jsonPath("$.cost").value(2))
            .andExpect(jsonPath("$.id").isNumber)
            .andExpect(jsonPath("$.id").value(Matchers.allOf(
                Matchers.greaterThanOrEqualTo(1),
                Matchers.lessThanOrEqualTo(2_000_000_000),
            )))
            .andRespond(
                withSuccess(
                    """{"id":12345,"cnt":1,"cost":"5.70","balance":"19994.30"}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        sender.sendSms("+79991234567", "Qleex: код 123456")
        server.verify()
    }

    @Test
    fun `fails over to mirror host www2 when primary connection fails`() {
        // Transport failure (connection refused) on smsc.ru → retry on
        // www2.smsc.ru, which succeeds. Mirrors the official smsc.ru client.
        server.expect(requestTo(Matchers.containsString("://smsc.ru/rest/send/")))
            .andRespond { throw java.io.IOException("connection refused") }
        server.expect(requestTo(Matchers.containsString("://www2.smsc.ru/rest/send/")))
            .andRespond(withSuccess("""{"id":7,"cnt":1}""", MediaType.APPLICATION_JSON))

        sender.sendSms("+79991234567", "Qleex: код 123456")

        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "sent").count())
        server.verify()
    }

    @Test
    fun `HTTP 5xx does NOT trigger mirror failover (real response from reachable host)`() {
        // A 5xx is a reachable host returning an error — NOT a transport failure,
        // so we must NOT fail over (only ONE request expected, to the primary).
        server.expect(requestTo(Matchers.containsString("://smsc.ru/rest/send/")))
            .andRespond(withServerError())

        assertThrows(SenderException::class.java) {
            sender.sendSms("+79991234567", "Qleex: код 123456")
        }
        server.verify()
    }

    @Test
    fun `verifyCredentials returns null when balance endpoint authenticates`() {
        // Preflight hits the zero-cost balance endpoint with the same auth path
        // as a send. A clean balance reply means credentials + IP are good.
        server.expect(requestTo(Matchers.containsString("/rest/balance/")))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess("""{"balance":"19994.30"}""", MediaType.APPLICATION_JSON))

        assertNull(sender.verifyCredentials())
        server.verify()
    }

    @Test
    fun `verifyCredentials returns the error_code reason on auth rejection`() {
        // error_code 2 = "authorise error" (wrong API password OR IP not in the
        // smsc.ru allow-list) — the exact prod failure. The preflight surfaces it
        // as a reason string the startup log can show, instead of throwing.
        server.expect(requestTo(Matchers.containsString("/rest/balance/")))
            .andRespond(withSuccess("""{"error":"authorise error","error_code":2}""", MediaType.APPLICATION_JSON))

        val reason = sender.verifyCredentials()
        assertNotNull(reason)
        assertTrue(reason!!.contains("error_code=2"), "reason should carry the smsc code: $reason")
        assertTrue(reason.contains("authorise error"), "reason should carry the smsc text: $reason")
    }

    @Test
    fun `verifyCredentials reports transport failure without throwing`() {
        // A transient smsc.ru outage at boot must not be mistaken for bad
        // credentials nor crash startup — it is reported as a reason string.
        server.expect(requestTo(Matchers.containsString("/rest/balance/")))
            .andRespond(withServerError())

        val reason = sender.verifyCredentials()
        assertNotNull(reason)
    }

    @Test
    fun `metrics track failed sends`() {
        server.expect(requestTo(Matchers.containsString("/rest/send/")))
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
