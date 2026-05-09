package com.qleex.auth.sender

import com.fasterxml.jackson.annotation.JsonProperty
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference

/**
 * Telegram Gateway API client (https://core.telegram.org/gateway/api).
 *
 * Token source: https://gateway.telegram.org/account/api ("Copy Token"). This
 * is a separate cabinet from the regular Bot API (`api.telegram.org`) and the
 * dev portal (`my.telegram.org`); using a Bot token here returns 401.
 *
 * Endpoints implemented:
 *   - `sendVerificationMessage` — issue a verification code to a phone number.
 *   - `checkVerificationStatus` — poll delivery status (we use this for the
 *     SMS-fallback decision after `fallbackDelaySeconds`).
 *   - `revokeVerificationMessage` — best-effort cancel a still-undelivered TG
 *     message (called once we hand the user off to SMS fallback).
 *
 * Audit-2026-05-09 Phase 6 (docs-verified 2026-05-09):
 *   - `payload` field is **not** an idempotency key — Telegram docs describe
 *     it as opaque metadata returned in delivery callbacks. We pass `otpId`
 *     as payload purely for tracing / correlation, NOT to dedupe billing.
 *     Spec-grade idempotency requires the `checkSendAbility` → reuse
 *     `request_id` flow (free second call) — backlog.
 *   - Field `ttl` (not `ttl_seconds`) per spec; range 30..3600.
 *   - `delivery_status.status` enum: sent / delivered / read / expired / revoked.
 *   - Webhook signature scheme (when callback_url is wired): documented but
 *     intentionally NOT consumed here — endpoint controller pending.
 *     [SenderProperties.callbackUrl] is currently guarded blank by
 *     [TelegramGatewayStartupValidator] until that controller lands.
 */
@Component
@ConditionalOnProperty("app.auth.senders.telegram-gateway.enabled", havingValue = "true")
class TelegramGatewayClient(
    private val props: SenderProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(TelegramGatewayClient::class.java)

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(props.telegramGateway.baseUrl)
        .defaultHeader("Authorization", "Bearer ${props.telegramGateway.token}")
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
            ).also { it.setReadTimeout(Duration.ofSeconds(5)) }
        )
        .build()

    // remaining_balance is reported inline in every billed-call response;
    // expose as a low-cardinality gauge so ops can alert on imminent bottom-out
    // without polling a (non-existent) `getBalance` endpoint. AtomicReference
    // because Micrometer's gauge is read on scrape, not on update.
    private val remainingBalance = AtomicReference<Double?>(null).also { ref ->
        meterRegistry.gauge("tg_gateway.remaining_balance", ref) { it.get() ?: Double.NaN }
    }

    @CircuitBreaker(name = "tg-gateway")
    fun sendVerificationMessage(phone: String, code: String, payload: String? = null): GatewaySendResult {
        // E.164 normalization: TG Gateway rejects whitespace / dashes / parens
        // with HTTP 400 (`PHONE_NUMBER_INVALID`). Phone is already validated
        // upstream (PhoneOtpRequestDto @Pattern), but operators occasionally
        // receive numbers from CSV / clipboard with stray formatting; strip
        // here as a final defence so a misformatted input degrades to retry
        // rather than a hard 400.
        val normalizedPhone = normalizeE164(phone)

        val request = buildMap<String, Any?> {
            put("phone_number", normalizedPhone)
            put("code", code)
            put("ttl", props.telegramGateway.ttlSeconds)
            payload?.let { put("payload", it) }
            // callback_url intentionally never sent until a webhook controller
            // is built — guarded by TelegramGatewayStartupValidator.
            props.telegramGateway.callbackUrl.ifBlank { null }?.let { put("callback_url", it) }
        }

        return try {
            val response = restClient.post()
                .uri("/sendVerificationMessage")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(GatewayApiResponse::class.java)
                ?: throw SenderException("tg_gateway", null, "Empty response")

            if (!response.ok) {
                throw SenderException("tg_gateway", null, response.error ?: "Unknown error")
            }

            val result = requireNotNull(response.result) { "TG Gateway success without result" }
            updateBalanceMetric(result)
            meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "sent").increment()
            GatewaySendResult(
                requestId = result.requestId,
                requestCost = result.requestCost,
                remainingBalance = result.remainingBalance,
            )
        } catch (e: SenderException) {
            meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").increment()
            throw e
        } catch (e: Exception) {
            meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").increment()
            throw SenderException("tg_gateway", null, "TG Gateway request failed: ${e.message}", e)
        }
    }

    /**
     * @CircuitBreaker(name="tg-gateway") shares the CB instance with
     * sendVerificationMessage. Annotated specifically for the fail-fast
     * benefit when the CB is already OPEN (contributed by send failures):
     * a CallNotPermittedException is thrown before the 5s read timeout,
     * caught by the inner try, and the fallback "unknown" returns
     * immediately. Caller (PhoneCodeDeliveryService) treats "unknown"
     * as "deliver via SMS", so faster fallback = better UX.
     *
     * Note: from the CB's POV every successful invocation here counts
     * as a "successful call" (the AOP proxy sees the catch-and-return).
     * That under-reports failure rate, but the dominant traffic is
     * sendVerificationMessage, which DOES count failures correctly,
     * so the CB stays accurate at the instance level.
     */
    @CircuitBreaker(name = "tg-gateway")
    fun checkDeliveryStatus(requestId: String): String = try {
        val response = restClient.post()
            .uri("/checkVerificationStatus")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("request_id" to requestId))
            .retrieve()
            .body(GatewayApiResponse::class.java)
        response?.result?.let { updateBalanceMetric(it) }
        response?.result?.deliveryStatus?.status ?: "unknown"
    } catch (e: Exception) {
        log.warn("Failed to check delivery status for requestId={}: {}", requestId, e.message)
        meterRegistry.counter("tg_gateway.status_check", "result", "unknown").increment()
        "unknown"
    }

    /**
     * Best-effort cancel of an undelivered verification message.
     *
     * Per Telegram docs: "If the message has already been delivered or read,
     * it will not be removed." Returns the boolean `result` from the API; we
     * never propagate failure to the caller — revoke is a courtesy to
     * Telegram (so its TTL doesn't keep the slot open after we've fallen back
     * to SMS) and a no-op on failure is fine.
     *
     * Called by [PhoneCodeDeliveryService.runFallbackCheck] after a successful
     * SMS-fallback send so Telegram's billing TTL refund + status finalisation
     * happen on schedule rather than at the natural ttl expiry.
     */
    @CircuitBreaker(name = "tg-gateway")
    fun revokeVerificationMessage(requestId: String): Boolean = try {
        val response = restClient.post()
            .uri("/revokeVerificationMessage")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("request_id" to requestId))
            .retrieve()
            .body(GatewayApiResponse::class.java)
        val accepted = response?.ok == true
        meterRegistry.counter("tg_gateway.revoke", "result", if (accepted) "ok" else "rejected").increment()
        accepted
    } catch (e: Exception) {
        log.warn("Failed to revoke TG verification for requestId={}: {}", requestId, e.message)
        meterRegistry.counter("tg_gateway.revoke", "result", "error").increment()
        false
    }

    private fun updateBalanceMetric(result: GatewayResult) {
        result.remainingBalance?.let { remainingBalance.set(it) }
    }

    companion object {
        // Strip the characters Telegram Gateway rejects in E.164 — all
        // ASCII whitespace plus dashes and parentheses. We intentionally do
        // NOT do full libphonenumber-style country-detection here; that is
        // already responsibility of upstream validation, and a heavyweight
        // dep just for whitespace cleanup is overkill.
        private val E164_FORMATTING_NOISE = Regex("[\\s\\-()]+")

        internal fun normalizeE164(phone: String): String =
            phone.replace(E164_FORMATTING_NOISE, "")
    }
}

data class GatewaySendResult(
    val requestId: String,
    val requestCost: Double? = null,
    val remainingBalance: Double? = null,
)

data class GatewayApiResponse(
    val ok: Boolean = false,
    val result: GatewayResult? = null,
    val error: String? = null,
)

data class GatewayResult(
    @JsonProperty("request_id") val requestId: String = "",
    @JsonProperty("phone_number") val phoneNumber: String? = null,
    @JsonProperty("delivery_status") val deliveryStatus: DeliveryStatusObj? = null,
    @JsonProperty("request_cost") val requestCost: Double? = null,
    @JsonProperty("is_refunded") val isRefunded: Boolean? = null,
    @JsonProperty("remaining_balance") val remainingBalance: Double? = null,
    @JsonProperty("payload") val payload: String? = null,
)

data class DeliveryStatusObj(val status: String = "")
