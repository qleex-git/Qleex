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
 * **API**: REST + JSON via `POST /rest/send/`. Authentication uses
 * `apikey` (independently revocable in cabinet → Settings → API,
 * unlike login+psw which couples API access with cabinet sign-in).
 *
 * **Response shape**:
 *   - Success: `{"id": <int>, "cnt": 1, "cost": "...", "balance": "..."}`
 *   - Error:   `{"error": "...", "error_code": <1..9>}`
 *
 * Error codes (per smsc.ru/api/): 1 auth, 2 phone format, 3 params,
 * 4 IP block, 5 balance exhausted, 6 message constraints, 7 recipient
 * blocked, 8 internal error, 9 duplicate request. Mapped into
 * [SenderException.errorCode] for downstream classification.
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
                val body = buildMap<String, Any?> {
                    put("apikey", props.smscRu.apikey)
                    put("phones", phone)
                    put("mes", message)
                    if (props.smscRu.sender.isNotBlank()) put("sender", props.smscRu.sender)
                    put("fmt", FORMAT_JSON)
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
