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

    @CircuitBreaker(name = "tg-gateway")
    fun sendVerificationMessage(phone: String, code: String): GatewaySendResult {
        val request = mapOf(
            "phone_number" to phone,
            "code" to code,
            "ttl" to props.telegramGateway.ttlSeconds,
            "callback_url" to props.telegramGateway.callbackUrl.ifBlank { null },
        ).filterValues { it != null }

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

            meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "sent").increment()
            GatewaySendResult(requestId = response.result!!.requestId)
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
        response?.result?.deliveryStatus?.status ?: "unknown"
    } catch (e: Exception) {
        log.warn("Failed to check delivery status for requestId={}: {}", requestId, e.message)
        "unknown"
    }
}

data class GatewaySendResult(val requestId: String)

data class GatewayApiResponse(
    val ok: Boolean = false,
    val result: GatewayResult? = null,
    val error: String? = null,
)

data class GatewayResult(
    @JsonProperty("request_id") val requestId: String = "",
    @JsonProperty("phone_number") val phoneNumber: String? = null,
    @JsonProperty("delivery_status") val deliveryStatus: DeliveryStatusObj? = null,
)

data class DeliveryStatusObj(val status: String = "")
