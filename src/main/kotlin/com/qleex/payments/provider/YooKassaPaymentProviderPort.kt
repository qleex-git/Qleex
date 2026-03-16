package com.qleex.payments.provider

import com.qleex.common.exception.BusinessRuleException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.http.HttpClient
import java.time.Duration
import java.util.Locale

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
            val body = buildMap<String, Any?> {
                put("amount", mapOf(
                    "value" to kopecksToRubles(request.amountKopecks),
                    "currency" to "RUB",
                ))
                put("capture", request.capture)
                put("description", request.description)
                put("metadata", request.metadata)

                if (request.paymentMethodId != null) {
                    // Autopay: use saved payment_method_id, no confirmation redirect
                    put("payment_method_id", request.paymentMethodId)
                } else {
                    // Standard redirect or save-during-pay
                    put("confirmation", mapOf(
                        "type" to "redirect",
                        "return_url" to props.returnUrl,
                    ))
                }

                if (request.savePaymentMethod) {
                    put("save_payment_method", true)
                }

                if (request.merchantCustomerId != null) {
                    put("merchant_customer_id", request.merchantCustomerId)
                }
            }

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
            val paymentMethod = resp["payment_method"] as? Map<*, *>
            val pmSaved = paymentMethod?.get("saved") as? Boolean ?: false
            val pmId = paymentMethod?.get("id") as? String
            val expiresAt = (resp["expires_at"] as? String)?.let { java.time.Instant.parse(it) }

            CreatePaymentResponse(
                externalId = resp["id"] as String,
                status = mapStatus(resp["status"] as String),
                confirmationUrl = confirmationUrl,
                paymentMethodSaved = pmSaved,
                paymentMethodId = pmId,
                expiresAt = expiresAt,
            )
        }

    override fun refundPayment(request: RefundRequest): RefundResponse =
        withRetry(operation = "refundPayment") {
            val body = mapOf(
                "amount" to mapOf(
                    "value" to kopecksToRubles(request.amountKopecks),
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
            val amountKopecks = rublesToKopecks(amountValue)
            val currency = amountMap?.get("currency") as? String ?: "RUB"

            @Suppress("UNCHECKED_CAST")
            val metadata = (resp["metadata"] as? Map<String, Any?>)
                ?.mapValues { it.value?.toString() ?: "" }
                ?: emptyMap()

            val recipientAccountId = (resp["recipient"] as? Map<*, *>)?.get("account_id") as? String
            val expiresAt = (resp["expires_at"] as? String)?.let { java.time.Instant.parse(it) }

            ProviderPaymentDetails(
                status = mapStatus(resp["status"] as String),
                amountKopecks = amountKopecks,
                currency = currency,
                metadata = metadata,
                recipientAccountId = recipientAccountId,
                expiresAt = expiresAt,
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

    override fun bindCard(request: BindCardRequest): BindCardResponse =
        withRetry(operation = "bindCard") {
            val body = mapOf(
                "type" to "bank_card",
                "confirmation" to mapOf(
                    "type" to "redirect",
                    "return_url" to request.returnUrl,
                ),
                "merchant_customer_id" to request.merchantCustomerId,
            )

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/payment_methods")
                .header("Idempotence-Key", request.idempotencyKey.toString())
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa bindCard error: HTTP $code")
                    throw BusinessRuleException("Card binding provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            val confirmationUrl = (resp["confirmation"] as? Map<*, *>)?.get("confirmation_url") as? String

            BindCardResponse(
                externalPaymentId = resp["id"] as String,
                confirmationUrl = confirmationUrl,
            )
        }

    override fun getPaymentMethodDetails(paymentMethodId: String): ProviderPaymentMethodDetails =
        withRetry(operation = "getPaymentMethodDetails($paymentMethodId)") {
            @Suppress("UNCHECKED_CAST")
            val resp = restClient.get()
                .uri("/payment_methods/$paymentMethodId")
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa getPaymentMethodDetails error: HTTP $code for $paymentMethodId")
                    throw BusinessRuleException("Payment method provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            val card = resp["card"] as? Map<*, *>

            ProviderPaymentMethodDetails(
                paymentMethodId = resp["id"] as String,
                active = resp["saved"] as? Boolean ?: false,
                cardType = card?.get("card_type") as? String,
                cardLast4 = card?.get("last4") as? String,
                cardExpiryMonth = (card?.get("expiry_month") as? String)?.toIntOrNull(),
                cardExpiryYear = (card?.get("expiry_year") as? String)?.toIntOrNull(),
            )
        }

    override fun capturePayment(externalId: String, amountKopecks: Int?, idempotencyKey: String?): CaptureResult =
        withRetry(operation = "capturePayment($externalId)") {
            val body: Any = if (amountKopecks != null) {
                mapOf("amount" to mapOf(
                    "value" to kopecksToRubles(amountKopecks),
                    "currency" to "RUB",
                ))
            } else {
                emptyMap<String, Any>()
            }

            val key = idempotencyKey ?: java.util.UUID.randomUUID().toString()

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/payments/$externalId/capture")
                .header("Idempotence-Key", key)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa capturePayment error: HTTP $code for payment $externalId")
                    throw BusinessRuleException("Payment capture provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            CaptureResult(
                externalId = resp["id"] as String,
                status = mapStatus(resp["status"] as String),
            )
        }

    override fun cancelPayment(externalId: String, idempotencyKey: String?): CancelResult =
        withRetry(operation = "cancelPayment($externalId)") {
            val key = idempotencyKey ?: java.util.UUID.randomUUID().toString()

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/payments/$externalId/cancel")
                .header("Idempotence-Key", key)
                .body(emptyMap<String, Any>())
                .retrieve()
                .onStatus(HttpStatusCode::isError) { _, response ->
                    val code = response.statusCode
                    log.error("YooKassa cancelPayment error: HTTP $code for payment $externalId")
                    throw BusinessRuleException("Payment cancel provider error: $code")
                }
                .body(Map::class.java)!! as Map<String, Any?>

            CancelResult(
                externalId = resp["id"] as String,
                status = mapStatus(resp["status"] as String),
            )
        }

    /** Locale-safe: always uses dot as decimal separator regardless of JVM locale */
    private fun kopecksToRubles(kopecks: Int): String =
        String.format(Locale.US, "%.2f", kopecks / 100.0)

    /** BigDecimal-safe: avoids floating-point truncation (e.g. "10.01" * 100 = 1000 with Double) */
    private fun rublesToKopecks(rubles: String): Int =
        BigDecimal(rubles).multiply(BigDecimal(100)).setScale(0, RoundingMode.HALF_UP).intValueExact()

    private fun mapStatus(status: String): ProviderPaymentStatus = when (status) {
        "succeeded" -> ProviderPaymentStatus.SUCCEEDED
        "canceled" -> ProviderPaymentStatus.CANCELED
        "waiting_for_capture" -> ProviderPaymentStatus.WAITING_FOR_CAPTURE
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
