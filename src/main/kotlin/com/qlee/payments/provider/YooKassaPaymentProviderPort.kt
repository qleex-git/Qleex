package com.qlee.payments.provider

import com.qlee.common.exception.BusinessRuleException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

class YooKassaPaymentProviderPort(private val props: YooKassaProperties) : PaymentProviderPort {

    private val log = LoggerFactory.getLogger(javaClass)

    init {
        check(props.shopId.isNotBlank()) { "YOOKASSA_SHOP_ID must be configured when using YOOKASSA provider" }
        check(props.secretKey.isNotBlank()) { "YOOKASSA_SECRET_KEY must be configured when using YOOKASSA provider" }
    }

    private val restClient = RestClient.builder()
        .baseUrl("https://api.yookassa.ru/v3")
        .defaultHeaders { h ->
            h.setBasicAuth(props.shopId, props.secretKey)
            h.contentType = MediaType.APPLICATION_JSON
        }
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
            ).also { it.setReadTimeout(Duration.ofSeconds(30)) }
        )
        .build()

    override fun createPayment(request: CreatePaymentRequest): CreatePaymentResponse =
        withRetry(operation = "createPayment") {
            val body = mapOf(
                "amount" to mapOf(
                    "value" to "%.2f".format(request.amountKopecks / 100.0),
                    "currency" to "RUB",
                ),
                "capture" to true,
                "confirmation" to mapOf(
                    "type" to "redirect",
                    "return_url" to "${props.returnUrl}/${request.metadata["booking_id"]}",
                ),
                "description" to request.description,
                "metadata" to request.metadata,
            )

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/payments")
                .header("Idempotence-Key", request.idempotencyKey.toString())
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa createPayment error: HTTP $code")
                    throw BusinessRuleException("Payment provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            val confirmationUrl = (resp["confirmation"] as? Map<*, *>)?.get("confirmation_url") as? String

            CreatePaymentResponse(
                externalId = resp["id"] as String,
                status = mapStatus(resp["status"] as String),
                confirmationUrl = confirmationUrl,
            )
        }

    override fun refundPayment(request: RefundRequest): RefundResponse =
        withRetry(operation = "refundPayment") {
            val body = mapOf(
                "amount" to mapOf(
                    "value" to "%.2f".format(request.amountKopecks / 100.0),
                    "currency" to "RUB",
                ),
                "payment_id" to request.externalId,
            )

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/refunds")
                .header("Idempotence-Key", request.idempotencyKey.toString())
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa refundPayment error: HTTP $code")
                    throw BusinessRuleException("Refund provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            RefundResponse(
                refundId = resp["id"] as String,
                status = resp["status"] as String,
            )
        }

    override fun getPaymentStatus(externalId: String): ProviderPaymentStatus =
        getPaymentDetails(externalId).status

    override fun getPaymentDetails(externalId: String): ProviderPaymentDetails =
        withRetry(operation = "getPaymentDetails($externalId)") {
            @Suppress("UNCHECKED_CAST")
            val resp = restClient.get()
                .uri("/payments/$externalId")
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa getPaymentDetails error: HTTP $code for payment $externalId")
                    throw BusinessRuleException("Payment provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            val amountMap = resp["amount"] as? Map<*, *>
            val amountValue = amountMap?.get("value") as? String ?: "0.00"
            val amountKopecks = (amountValue.toDouble() * 100).toInt()
            val currency = amountMap?.get("currency") as? String ?: "RUB"

            @Suppress("UNCHECKED_CAST")
            val metadata = (resp["metadata"] as? Map<String, Any?>)
                ?.mapValues { it.value?.toString() ?: "" }
                ?: emptyMap()

            val recipientAccountId = (resp["recipient"] as? Map<*, *>)?.get("account_id") as? String

            ProviderPaymentDetails(
                status = mapStatus(resp["status"] as String),
                amountKopecks = amountKopecks,
                currency = currency,
                metadata = metadata,
                recipientAccountId = recipientAccountId,
            )
        }

    override fun getRefundDetails(refundId: String): ProviderRefundDetails =
        withRetry(operation = "getRefundDetails($refundId)") {
            @Suppress("UNCHECKED_CAST")
            val resp = restClient.get()
                .uri("/refunds/$refundId")
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa getRefundDetails error: HTTP $code for refund $refundId")
                    throw BusinessRuleException("Payment provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            val status = when (resp["status"] as? String) {
                "succeeded" -> ProviderRefundStatus.SUCCEEDED
                "failed" -> ProviderRefundStatus.FAILED
                else -> ProviderRefundStatus.PENDING
            }
            ProviderRefundDetails(status = status, refundId = refundId)
        }

    private fun mapStatus(status: String): ProviderPaymentStatus = when (status) {
        "succeeded" -> ProviderPaymentStatus.SUCCEEDED
        "canceled" -> ProviderPaymentStatus.CANCELED
        else -> ProviderPaymentStatus.PENDING
    }

    private fun <T> withRetry(maxAttempts: Int = 3, operation: String, block: () -> T): T {
        var lastEx: Exception? = null
        repeat(maxAttempts) { attempt ->
            try {
                return block()
            } catch (e: Exception) {
                lastEx = e
                if (attempt < maxAttempts - 1) {
                    log.warn(
                        "YooKassa {}: attempt {}/{} failed: {}",
                        operation, attempt + 1, maxAttempts, e.message
                    )
                    Thread.sleep(500L * (attempt + 1))
                }
            }
        }
        throw lastEx!!
    }
}
