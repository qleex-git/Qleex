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
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import java.net.URI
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
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
            ).also { it.setReadTimeout(Duration.ofSeconds(15)) }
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
                    putAll(authEntries())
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
                val response = postWithMirrorFailover(body)

                if (response.error != null) {
                    val code = response.errorCode?.toString()
                    // error_code 9 is overloaded by smsc.ru into two conditions that
                    // share a code but NOT a meaning:
                    //   • "duplicate request, wait a minute" — smsc.ru ALREADY accepted
                    //     an identical message in the last minute, so the SMS is on its
                    //     way to the recipient. This only happens because a slow response
                    //     made a transport-level retry (mirror-failover / @Retry) re-POST
                    //     the same body. Throwing here turns an OTP that was actually
                    //     delivered into a user-facing 500 (then a 409 on the cooldown'd
                    //     retry). Treat it as a soft success.
                    //   • genuine flood / concurrent-connection throttle — a real
                    //     RATE_LIMITED signal SmsDeliveryService (notification path) must
                    //     still see so it can back off and reschedule.
                    // Distinguish by the message text, not by the code alone.
                    if (code == "9" && isDuplicateRequest(response.error)) {
                        log.warn(
                            "smsc.ru reported a duplicate send (error_code 9): the original " +
                                "identical message was already accepted — treating as delivered",
                        )
                        meterRegistry.counter("otp.delivery.duplicate", "provider", "smsc_ru").increment()
                        return@record
                    }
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

    /**
     * Auth parameters for an smsc.ru API call: `login`+`psw` when a login is
     * configured (the verified-working path for the `qleex` account), else
     * `apikey`. Mirrors the official smsc.ru client (empty login ⇒ apikey).
     * Trimmed to absorb a paste-with-newline ops footgun. Shared by [sendSms]
     * and [verifyCredentials] so both authenticate identically.
     */
    private fun authEntries(): Map<String, Any?> {
        val login = props.smscRu.login.trim()
        return if (login.isNotEmpty()) {
            mapOf("login" to login, "psw" to props.smscRu.password.trim())
        } else {
            mapOf("apikey" to props.smscRu.apikey.trim())
        }
    }

    /**
     * Zero-cost credential preflight — query the smsc.ru *balance* endpoint with
     * the configured auth. Sends NO SMS and costs nothing, but exercises the
     * exact auth path [sendSms] uses, so an auth/IP problem (`error_code 1`/`2`)
     * is caught at deploy time instead of on the first user's OTP.
     *
     * Returns `null` on success, otherwise a short machine-readable reason. Never
     * throws: a transport blip at boot must not be mistaken for bad credentials,
     * so it is reported as a reason string for the caller to log, not raised.
     */
    fun verifyCredentials(): String? = try {
        val body = buildMap<String, Any?> {
            putAll(authEntries())
            put("fmt", FORMAT_JSON)
        }
        val base = URI.create(props.smscRu.baseUrl.trimEnd('/'))
        val resp = restClient.post()
            .uri("$base/rest/balance/")
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .body(SmscRuResponse::class.java)
        when {
            resp == null -> "empty response from smsc.ru balance endpoint"
            resp.error != null -> "error_code=${resp.errorCode} (${resp.error})"
            else -> null
        }
    } catch (e: Exception) {
        "transport error: ${e.message}"
    }

    /**
     * POST the send request to smsc.ru, failing over to the mirror hosts
     * `www2.smsc.ru` … `www5.smsc.ru` ONLY on a transport failure (connection
     * refused / timeout / empty body) — mirroring the official smsc.ru client.
     * An HTTP 4xx/5xx or any parsed JSON response (success OR `error_code`) is a
     * real answer from a reachable host, so it is returned/propagated WITHOUT
     * failover (the API always replies 200 in normal operation).
     */
    private fun postWithMirrorFailover(body: Map<String, Any?>): SmscRuResponse {
        val base = URI.create(props.smscRu.baseUrl.trimEnd('/'))
        val primary = "$base/rest/send/"
        // Mirrors www2..www5 apply ONLY to the real smsc.ru host. Derive them from the
        // parsed host (not a string-replace on the URL) so a non-default base-url — a
        // test stub or a proxy — degrades to primary-only instead of silently producing
        // MIRROR_HOSTS identical copies of an unreachable URL.
        val urls = if (base.host == "smsc.ru") {
            listOf(primary) + (2..MIRROR_HOSTS).map { i -> "${base.scheme}://www$i.smsc.ru${base.path}/rest/send/" }
        } else {
            listOf(primary)
        }
        var lastError: Exception? = null
        for (url in urls) {
            try {
                val resp = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(SmscRuResponse::class.java)
                if (resp != null) return resp
                // null = empty body (host reachable but no data) → try next mirror
            } catch (e: ResourceAccessException) {
                // Connection refused / timeout → host unreachable → try next mirror.
                lastError = e
            }
        }
        throw SenderException(
            "smsc_ru",
            null,
            "smsc.ru unreachable on all ${urls.size} hosts (primary + mirrors)",
            lastError,
        )
    }

    /**
     * True when an `error_code 9` payload is the "duplicate request" variant
     * (an identical message was already accepted in the last minute) rather
     * than the genuine flood / concurrent-connection throttle. smsc.ru phrases
     * this as "duplicate request, wait a minute" (EN) or "дубликат" (RU
     * cabinets), so match both stems case-insensitively.
     */
    private fun isDuplicateRequest(error: String?): Boolean {
        val e = error?.lowercase() ?: return false
        return e.contains("dupl") || e.contains("дубл")
    }

    companion object {
        // smsc.ru `fmt` enum: 0 plain, 1 csv, 2 xml, 3 json. We always want JSON.
        private const val FORMAT_JSON = 3

        // Mirror hosts www2..www5.smsc.ru (official client uses the same 1+4 set).
        private const val MIRROR_HOSTS = 5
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
