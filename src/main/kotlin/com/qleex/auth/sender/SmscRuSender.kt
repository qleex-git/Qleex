package com.qleex.auth.sender

import com.fasterxml.jackson.annotation.JsonProperty
import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import io.github.resilience4j.retry.annotation.Retry
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

/**
 * SMSC.ru (https://smsc.ru) — primary SMS provider for OTP delivery.
 *
 * **API**: REST + JSON via `POST /rest/send/`. Authentication: when
 * `app.auth.senders.smsc-ru.login` is set, send `login`+`psw` (cabinet
 * credentials — the verified-working path for the `qleex` account);
 * otherwise send `apikey` (independently revocable in cabinet → Settings
 * → API). Mirrors the official smsc.ru client (empty login ⇒ apikey).
 * Per smsc.ru/api/http/, the API always returns HTTP 200 — failures
 * are signalled via `error_code` in the JSON body, not via HTTP
 * status. Treat any non-200 from the transport as a network error.
 *
 * **Response shape**:
 *   - Success: `{"id": <long>, "cnt": <int>, "cost": "...", "balance": "..."}`
 *   - Error:   `{"error": "...", "error_code": <1..9>}`
 *
 * **Error codes** (verified against https://smsc.ru/api/http/, 2026-05-09):
 *   1 — authentication error
 *   2 — invalid login/password OR IP not authorized
 *   3 — invalid request format
 *   4 — IP blocked by smsc.ru
 *   5 — invalid request data
 *   6 — message sent but recipient delivery failed (still billed)
 *   7 — invalid phone/email
 *   8 — invalid sender/signature
 *   9 — too many concurrent requests (throttling)
 *
 * Mapped into [SenderException.errorCode] (string) so downstream
 * `SmsDeliveryService.classifyError` can route them to the right
 * `FailureClass` (PERMANENT / TRANSIENT / INVALID_RECIPIENT / RATE_LIMITED).
 *
 * Resilience4j instance name `sms` (provider-agnostic). Switching
 * providers does not require changing CB / bulkhead / retry config.
 */
@Component
@ConditionalOnProperty("app.auth.senders.smsc-ru.enabled", havingValue = "true")
class SmscRuSender(
    private val props: SenderProperties,
    private val meterRegistry: MeterRegistry,
    private val apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics,
) : SmsSender {
    private val log = LoggerFactory.getLogger(SmscRuSender::class.java)

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(props.smscRu.baseUrl)
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
            ).also { it.setReadTimeout(Duration.ofSeconds(5)) }
        )
        .build()

    @CircuitBreaker(name = "sms")
    @Bulkhead(name = "sms")
    @Retry(name = "sms")
    override fun sendSms(phone: String, message: String) {
        try {
            apiMetrics.record(
                com.qleex.analytics.telemetry.ExternalApiMetrics.Providers.SMS,
                com.qleex.analytics.telemetry.ExternalApiMetrics.Operations.SEND_SMS,
            ) {
                // Trim apikey + sender to absorb a paste-with-newline ops
                // footgun (Lockbox values pasted from a terminal sometimes
                // carry a trailing \n and produce error_code 1 forever
                // until someone notices). `mes` is operator-controlled
                // (Qleex: код NNNNNN) so we don't trim — preserves spacing
                // exactly as composed by PhoneCodeDeliveryService.
                val body = buildMap<String, Any?> {
                    // Auth: login+psw when a login is configured, else apikey.
                    // Mirrors the official smsc.ru client (empty login ⇒ apikey).
                    val login = props.smscRu.login.trim()
                    if (login.isNotEmpty()) {
                        put("login", login)
                        put("psw", props.smscRu.password.trim())
                    } else {
                        put("apikey", props.smscRu.apikey.trim())
                    }
                    put("phones", phone)
                    put("mes", message)
                    // Cyrillic OTP bodies ("Qleex: код NNNNNN") — declare UTF-8
                    // explicitly so smsc.ru doesn't mis-decode them (the official
                    // smsc.ru client always sends charset=utf-8).
                    put("charset", "utf-8")
                    val sender = props.smscRu.sender.trim()
                    if (sender.isNotEmpty()) put("sender", sender)
                    put("fmt", FORMAT_JSON)
                    // F3 audit-2026-05-09: per-request tracking ID for status-query correlation.
                    // smsc.ru `id` is Int32 (1..2147483647); epoch millis overflow that range.
                    // Modulo keeps the value in 1..2_000_000_000 — unique enough for correlation.
                    put("id", (System.currentTimeMillis() % 2_000_000_000L + 1L).toInt())
                    // F4 audit-2026-05-09: OTP validity window. smsc.ru `valid` is in HH:MM format
                    // (docs-verified 2026-05-11 — bare integer = hours, not minutes; "00:10" = 10 min).
                    put("valid", "00:10")
                    // F4: cost=2 returns cost + message-part count + id in the response body.
                    // Does NOT cap price — billing is unaffected (docs-verified 2026-05-11).
                    put("cost", 2)
                }
                val response = restClient.post()
                    .uri("/rest/send/")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(SmscRuResponse::class.java)
                    ?: throw SenderException("smsc_ru", null, "Empty response")

                if (response.error != null) {
                    val code = response.errorCode?.toString()
                    throw SenderException(
                        "smsc_ru", code,
                        "smsc.ru error: error=${response.error}, error_code=$code",
                    )
                }
                if (response.id == null) {
                    throw SenderException(
                        "smsc_ru", null,
                        "smsc.ru malformed success response (no id field)",
                    )
                }
            }
            meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "sent").increment()
        } catch (e: SenderException) {
            meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").increment()
            throw e
        } catch (e: Exception) {
            meterRegistry.counter("otp.delivery", "provider", "smsc_ru", "status", "failed").increment()
            throw SenderException("smsc_ru", null, "smsc.ru request failed: ${e.message}", e)
        }
    }

    companion object {
        // smsc.ru `fmt` enum: 0 plain, 1 csv, 2 xml, 3 json. We always want JSON.
        private const val FORMAT_JSON = 3
    }
}

data class SmscRuResponse(
    val id: Long? = null,
    val cnt: Int? = null,
    val cost: String? = null,
    val balance: String? = null,
    val error: String? = null,
    @JsonProperty("error_code") val errorCode: Int? = null,
)
