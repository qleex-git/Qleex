package com.qleex.payments.provider

import com.qleex.common.exception.BusinessRuleException
import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptPaymentObject
import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * T-Bank (Tinkoff) acquiring provider implementation.
 *
 * - Auth: SHA-256 Token signature
 * - Amounts: kopecks as Long (JSON number; T-Bank accepts integer up to INT64)
 * - Idempotency: OrderId uniqueness
 * - Two-stage: PayType "T" → AUTHORIZED status
 * - Cancel + Refund: same endpoint POST /v2/Cancel (refund = Cancel with Amount)
 * - Status: POST /v2/GetState (not GET)
 * - Recurring: Init → Charge(RebillId)
 * - Card binding: AddCard(CheckType=3DSHOLD) — redirect flow
 */
class TBankPaymentProviderPort(
    private val props: TBankProperties,
    private val signer: TBankSigner,
    private val customerService: TBankCustomerService,
    private val apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics,
    private val clock: Clock,
) : PaymentProviderPort {

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Decode T-Bank's JSON body, refusing empty 2xx responses. A `!!` here would NPE on
     * proxy-truncated bodies and bypass `@CircuitBreaker(name="tbank")` failure recording
     * because `NullPointerException` is not in the breaker's `recordExceptions` list.
     * Throwing a typed `IllegalStateException` keeps the failure in CB statistics so the
     * breaker opens as designed instead of looking like a one-off NPE.
     */
    @Suppress("UNCHECKED_CAST")
    private fun Map<*, *>?.asTBankMap(): Map<String, Any?> =
        this as? Map<String, Any?>
            ?: throw IllegalStateException("T-Bank: empty or non-Map response body")

    internal val restClient: RestClient = RestClient.builder()
        .baseUrl(props.baseUrl)
        .defaultHeaders { h ->
            h.contentType = MediaType.APPLICATION_JSON
        }
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
            ).also { it.setReadTimeout(Duration.ofSeconds(30)) }
        )
        .build()

    /**
     * createPayment — maps to T-Bank Init (+ optional Charge for autopay).
     *
     * OrderId = idempotencyKey.toString() (UUID ≤36, T-Bank limit).
     * PayType: "T" (two-stage) or "O" (one-stage) based on request.capture.
     * Recurrent: "Y" if savePaymentMethod.
     * CustomerKey = merchantCustomerId.
     */
    @CircuitBreaker(name = "tbank")
    @Bulkhead(name = "tbank")
    override fun createPayment(request: CreatePaymentRequest): CreatePaymentResponse =
        withRetry(operation = "createPayment") {
            // Ensure customer exists (lazy, idempotent)
            request.merchantCustomerId?.let { customerService.ensureCustomer(java.util.UUID.fromString(it)) }

            val params = buildMap<String, Any?> {
                put("TerminalKey", props.terminalKey)
                put("Amount", request.amountKopecks)
                put("OrderId", request.idempotencyKey.toString())
                // T-Bank Init.Description hard limit is 140 characters; longer
                // values return ErrorCode 1051. Description is composed from
                // user-controlled snapshot fields (service.name + master.displayName)
                // which can each grow well past 140 — silent truncation here is
                // safer than failing the whole booking on the payment provider.
                // Audit-2026-05-09 (T-Bank docs verification).
                put("Description", request.description.take(140))
                put("PayType", if (request.capture) "O" else "T")

                if (request.merchantCustomerId != null) {
                    put("CustomerKey", request.merchantCustomerId)
                }
                if (request.savePaymentMethod) {
                    put("Recurrent", "Y")
                }
                if (request.operationContext != null) {
                    put("OperationInitiatorType", mapOperationContext(request.operationContext))
                }
            }

            val token = signer.sign(params)
            val body = buildMap<String, Any?> {
                putAll(params)
                put("Token", token)

                // DATA — secondary debug key, not guaranteed in webhooks
                if (request.metadata.isNotEmpty()) {
                    put("DATA", request.metadata)
                }

                // 54-ФЗ онлайн-чек (T-Bank → ОФД → email/SMS клиенту).
                // Receipt передаётся только если builder включён И вызывающий код собрал Receipt.
                request.receipt?.takeIf { props.receiptEnabled }?.let { receipt ->
                    put("Receipt", buildReceiptMap(receipt))
                }

                // Notification URL
                if (props.notificationUrl.isNotBlank()) {
                    put("NotificationURL", props.notificationUrl)
                }

                // Success/Fail URLs for redirect
                if (props.successUrl.isNotBlank()) put("SuccessURL", props.successUrl)
                if (props.failUrl.isNotBlank()) put("FailURL", props.failUrl)
            }

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/Init")
                .body(body)
                .retrieve()
                .body(Map::class.java).asTBankMap()

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""
            if (!success && errorCode != "0") {
                log.error("T-Bank Init error: errorCode={}, message={}", errorCode, resp["Message"])
                throw BusinessRuleException("Ошибка платёжного провайдера: $errorCode — ${resp["Message"]}")
            }

            val paymentId = resp["PaymentId"]?.toString()
                ?: throw BusinessRuleException("T-Bank Init: отсутствует PaymentId")
            val paymentUrl = resp["PaymentURL"] as? String

            // For autopay: Init → Charge (RebillId)
            if (request.paymentMethodId != null) {
                return@withRetry handleAutopayCharge(paymentId, request.paymentMethodId, request)
            }

            CreatePaymentResponse(
                externalId = paymentId,
                status = mapStatus(resp["Status"]?.toString()),
                confirmationUrl = paymentUrl,
                paymentMethodSaved = false,  // saved flag comes from AUTHORIZED notification with RebillId
                paymentMethodId = null,
                expiresAt = if (!request.capture) Instant.now(clock).plus(props.holdDurationDays.toLong(), ChronoUnit.DAYS) else null,
            )
        }

    private fun handleAutopayCharge(
        paymentId: String,
        rebillId: String,
        request: CreatePaymentRequest,
    ): CreatePaymentResponse {
        // F61: Mastercard / Visa stored-credential mandates require recurring
        // charges to carry `OperationInitiatorType=R` so the issuer can
        // distinguish merchant-initiated transactions (MIT) from cardholder-
        // initiated ones. Without this, the Init that established the
        // RebillId correctly tagged the parent payment, but the Charge call
        // sat in CIT space and could be declined by stricter issuers.
        val chargeParams = mapOf<String, Any?>(
            "TerminalKey" to props.terminalKey,
            "PaymentId" to paymentId,
            "RebillId" to rebillId,
            "OperationInitiatorType" to mapOperationContext(OperationContext.RECURRING),
        )
        val chargeToken = signer.sign(chargeParams)
        val chargeBody = buildMap<String, Any?> {
            putAll(chargeParams)
            put("Token", chargeToken)
            // 54-ФЗ. Receipt also belongs on the recurring Charge call,
            // not just the parent Init — the OFD receipt for an autopay
            // charge needs to register at the moment funds move, which
            // is the Charge transaction. Without it, recurring charges
            // bypass fiscalisation. Receipt is excluded from Token
            // signing by TBankSigner.EXCLUDED_KEYS.
            request.receipt?.takeIf { props.receiptEnabled }?.let { receipt ->
                put("Receipt", buildReceiptMap(receipt))
            }
        }

        @Suppress("UNCHECKED_CAST")
        val chargeResp = restClient.post()
            .uri("/v2/Charge")
            .body(chargeBody)
            .retrieve()
            .body(Map::class.java).asTBankMap()

        val chargeSuccess = chargeResp["Success"] as? Boolean ?: false
        val chargeErrorCode = chargeResp["ErrorCode"]?.toString() ?: ""
        if (!chargeSuccess && chargeErrorCode != "0") {
            log.error("T-Bank Charge error: errorCode={}, message={}", chargeErrorCode, chargeResp["Message"])
            throw BusinessRuleException("Ошибка автоплатежа: $chargeErrorCode — ${chargeResp["Message"]}")
        }

        // F64: T-Bank's Charge response can return Status="NEW" or omit it
        // entirely while the issuer call is still in flight. Treating that
        // as the terminal status causes the booking to remain PENDING forever
        // even though GetState a moment later reports CONFIRMED/REJECTED.
        // Fall back to GetState so the synchronous return value reflects
        // the actual issuer outcome — webhook will still arrive later but
        // we don't need to wait for it.
        val rawChargeStatus = chargeResp["Status"]?.toString()
        val chargeStatus = mapStatus(rawChargeStatus)
        val finalStatus = if (rawChargeStatus.isNullOrBlank() ||
            rawChargeStatus.equals("NEW", ignoreCase = true) ||
            rawChargeStatus.equals("AUTHORIZING", ignoreCase = true)
        ) {
            try {
                val state = callGetState(paymentId)
                val polled = mapStatus(state["Status"]?.toString())
                log.debug(
                    "T-Bank Charge fallback to GetState: paymentId={}, chargeStatus={}, polledStatus={}",
                    paymentId, rawChargeStatus, state["Status"],
                )
                polled
            } catch (ex: Exception) {
                log.warn(
                    "T-Bank Charge GetState fallback failed for paymentId={}: {} (using charge status={})",
                    paymentId, ex.message, rawChargeStatus,
                )
                chargeStatus
            }
        } else {
            chargeStatus
        }

        return CreatePaymentResponse(
            externalId = paymentId,
            status = finalStatus,
            confirmationUrl = null,  // autopay — no redirect
            paymentMethodSaved = false,
            paymentMethodId = null,
            expiresAt = if (!request.capture) Instant.now(clock).plus(props.holdDurationDays.toLong(), ChronoUnit.DAYS) else null,
        )
    }

    /**
     * capturePayment — maps to T-Bank POST /v2/Confirm.
     * PaymentId in body. Optional Amount for partial capture.
     * No ExternalRequestId — Confirm doesn't document it.
     * Idempotency through internal operation ledger + PaymentId uniqueness.
     */
    @CircuitBreaker(name = "tbank")
    @Bulkhead(name = "tbank")
    override fun capturePayment(
        externalId: String,
        amountKopecks: Long?,
        idempotencyKey: String?,
        receipt: Receipt?,
    ): CaptureResult =
        withRetry(operation = "capturePayment($externalId)") {
            val params = buildMap<String, Any?> {
                put("TerminalKey", props.terminalKey)
                put("PaymentId", externalId)
                if (amountKopecks != null) put("Amount", amountKopecks)
            }
            val token = signer.sign(params)
            val body = buildMap<String, Any?> {
                putAll(params)
                put("Token", token)
                // 54-ФЗ. Confirm Receipt имеет приоритет над Init Receipt для двухстадийных платежей.
                receipt?.takeIf { props.receiptEnabled }?.let { r ->
                    put("Receipt", buildReceiptMap(r))
                }
            }

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/Confirm")
                .body(body)
                .retrieve()
                .body(Map::class.java).asTBankMap()

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""
            if (!success && errorCode != "0") {
                log.error("T-Bank Confirm error: errorCode={}, message={}, paymentId={}", errorCode, resp["Message"], externalId)
                throw BusinessRuleException("Ошибка подтверждения платежа: $errorCode — ${resp["Message"]}")
            }

            CaptureResult(
                externalId = externalId,
                status = mapStatus(resp["Status"]?.toString()),
            )
        }

    /**
     * cancelPayment — maps to T-Bank POST /v2/Cancel without Amount (void authorization).
     */
    @CircuitBreaker(name = "tbank")
    @Bulkhead(name = "tbank")
    override fun cancelPayment(externalId: String, idempotencyKey: String?): CancelResult =
        withRetry(operation = "cancelPayment($externalId)") {
            val params = buildMap<String, Any?> {
                put("TerminalKey", props.terminalKey)
                put("PaymentId", externalId)
                // ExternalRequestId for idempotency (documented for Cancel)
                if (idempotencyKey != null) put("ExternalRequestId", idempotencyKey)
            }
            val token = signer.sign(params)
            val body = params + ("Token" to token)

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/Cancel")
                .body(body)
                .retrieve()
                .body(Map::class.java).asTBankMap()

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""
            if (!success && errorCode != "0") {
                log.error("T-Bank Cancel (void) error: errorCode={}, message={}, paymentId={}", errorCode, resp["Message"], externalId)
                throw BusinessRuleException("Ошибка отмены платежа: $errorCode — ${resp["Message"]}")
            }

            CancelResult(
                externalId = externalId,
                status = mapStatus(resp["Status"]?.toString()),
            )
        }

    /**
     * refundPayment — maps to T-Bank POST /v2/Cancel WITH Amount (same endpoint as cancel).
     * ExternalRequestId = idempotencyKey for refund idempotency.
     */
    @CircuitBreaker(name = "tbank")
    @Bulkhead(name = "tbank")
    override fun refundPayment(request: RefundRequest): RefundResponse =
        withRetry(operation = "refundPayment(${request.externalId})") {
            val params = buildMap<String, Any?> {
                put("TerminalKey", props.terminalKey)
                put("PaymentId", request.externalId)
                put("Amount", request.amountKopecks)
                put("ExternalRequestId", request.idempotencyKey.toString())
            }
            val token = signer.sign(params)
            val body = buildMap<String, Any?> {
                putAll(params)
                put("Token", token)
                // 54-ФЗ возвратный чек: Items суммой = Amount возврата.
                // Receipt в Cancel-запросе = пробивает чек "возврат прихода".
                request.receipt?.takeIf { props.receiptEnabled }?.let { receipt ->
                    put("Receipt", buildReceiptMap(receipt))
                }
            }

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/Cancel")
                .body(body)
                .retrieve()
                .body(Map::class.java).asTBankMap()

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""
            if (!success && errorCode != "0") {
                log.error("T-Bank Cancel (refund) error: errorCode={}, message={}, paymentId={}", errorCode, resp["Message"], request.externalId)
                throw BusinessRuleException("Ошибка возврата: $errorCode — ${resp["Message"]}")
            }

            RefundResponse(
                // T-Bank Cancel doesn't return a separate refund ID; use PaymentId as reference
                refundId = resp["PaymentId"]?.toString() ?: request.externalId,
                status = mapRefundStatus(resp["Status"]?.toString()),
            )
        }

    /**
     * getPaymentStatus — POST /v2/GetState (not GET!).
     */
    override fun getPaymentStatus(externalId: String): ProviderPaymentStatus =
        getPaymentDetails(externalId).status

    /**
     * getPaymentDetails — POST /v2/GetState.
     * Parses Amount, OrderId, Status. Hold expiry = configurable default.
     */
    override fun getPaymentDetails(externalId: String): ProviderPaymentDetails =
        withRetry(operation = "getPaymentDetails($externalId)") {
            val resp = callGetState(externalId)

            val rawStatus = resp["Status"]?.toString() ?: "UNKNOWN"
            val amountKopecks = (resp["Amount"] as? Number)?.toLong() ?: 0L

            ProviderPaymentDetails(
                status = mapStatus(rawStatus),
                amountKopecks = amountKopecks,
                currency = "RUB",
                metadata = emptyMap(),  // T-Bank doesn't return DATA in GetState reliably
                recipientAccountId = null,  // T-Bank doesn't expose this
                expiresAt = if (rawStatus == "AUTHORIZED") {
                    // T-Bank doesn't return exact expires_at; use configurable default
                    Instant.now(clock).plus(props.holdDurationDays.toLong(), ChronoUnit.DAYS)
                } else {
                    null
                },
            )
        }

    /**
     * getRefundDetails — T-Bank has no separate refund entity.
     * Reconcile via GetState → REFUNDED/PARTIAL_REFUNDED + our refund ledger.
     */
    override fun getRefundDetails(refundId: String): ProviderRefundDetails {
        // For T-Bank, refundId is the PaymentId (Cancel uses same PaymentId)
        val resp = callGetState(refundId)
        val rawStatus = resp["Status"]?.toString() ?: "UNKNOWN"

        val refundStatus = when (rawStatus) {
            "REFUNDED", "REVERSED" -> ProviderRefundStatus.SUCCEEDED
            "PARTIAL_REFUNDED", "PARTIAL_REVERSED" -> ProviderRefundStatus.SUCCEEDED
            "REJECTED", "AUTH_FAIL" -> ProviderRefundStatus.FAILED
            else -> ProviderRefundStatus.PENDING
        }

        return ProviderRefundDetails(status = refundStatus, refundId = refundId)
    }

    /**
     * bindCard — AddCustomer → POST /v2/AddCard(CheckType=3DSHOLD).
     * Redirect to bank form → RebillId in notification.
     * NOT AttachCard (requires PCI DSS / raw CardData).
     */
    override fun bindCard(request: BindCardRequest): BindCardResponse =
        withRetry(operation = "bindCard") {
            // Ensure customer exists first
            customerService.ensureCustomer(java.util.UUID.fromString(request.merchantCustomerId))

            val params = mapOf<String, Any?>(
                "TerminalKey" to props.terminalKey,
                "CustomerKey" to request.merchantCustomerId,
                "CheckType" to "3DSHOLD",
            )
            val token = signer.sign(params)
            val body = params + ("Token" to token)

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/AddCard")
                .body(body)
                .retrieve()
                .body(Map::class.java).asTBankMap()

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""
            if (!success && errorCode != "0") {
                log.error("T-Bank AddCard error: errorCode={}, message={}", errorCode, resp["Message"])
                throw BusinessRuleException("Ошибка привязки карты: $errorCode — ${resp["Message"]}")
            }

            BindCardResponse(
                externalPaymentId = resp["RequestKey"]?.toString() ?: request.idempotencyKey.toString(),
                confirmationUrl = resp["PaymentURL"] as? String,
            )
        }

    /**
     * getPaymentMethodDetails — POST /v2/GetCardList by CustomerKey.
     * Filter by CardId. Parse Pan → last4, ExpDate → month/year.
     */
    override fun getPaymentMethodDetails(paymentMethodId: String): ProviderPaymentMethodDetails =
        withRetry(operation = "getPaymentMethodDetails($paymentMethodId)") {
            // paymentMethodId for T-Bank is RebillId; we need CustomerKey to call GetCardList.
            // Since we don't have CustomerKey here, we return minimal info.
            // The full card details are populated from webhook notification (AUTHORIZED with RebillId).
            // This method is used as fallback only.
            ProviderPaymentMethodDetails(
                paymentMethodId = paymentMethodId,
                active = true,
                cardType = null,
                cardLast4 = null,
                cardExpiryMonth = null,
                cardExpiryYear = null,
            )
        }

    /**
     * 54-ФЗ. Закрывающий чек для авансов (PaymentMethod=prepayment/full_prepayment/advance).
     *
     * Передаётся когда услуга оказана (booking COMPLETED). Для DEPOSIT-flow это
     * trigger из BookingService.complete() — depositная позиция «закрывается» чеком
     * c PaymentMethod=full_payment.
     *
     * Source: https://developer.tbank.ru/eacq/api/send-closing-receipt
     */
    @CircuitBreaker(name = "tbank")
    @Bulkhead(name = "tbank")
    override fun sendClosingReceipt(externalId: String, receipt: Receipt): Boolean =
        withRetry(operation = "sendClosingReceipt($externalId)") {
            if (!props.receiptEnabled) {
                log.info("sendClosingReceipt skipped (receiptEnabled=false) for paymentId={}", externalId)
                return@withRetry false
            }
            val params = buildMap<String, Any?> {
                put("TerminalKey", props.terminalKey)
                put("PaymentId", externalId)
                put("Receipt", buildReceiptMap(receipt))
            }
            // T-Bank требует Token для подписи; sign-input — params без поля Receipt
            // (вложенные объекты в подпись не входят по спеке).
            val signInput = params.filterKeys { it != "Receipt" }
            val token = signer.sign(signInput)
            val body = params + ("Token" to token)

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/SendClosingReceipt")
                .body(body)
                .retrieve()
                .body(Map::class.java).asTBankMap()

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""
            if (!success && errorCode != "0") {
                log.error(
                    "T-Bank SendClosingReceipt error: errorCode={}, message={}, paymentId={}",
                    errorCode, resp["Message"], externalId,
                )
                throw BusinessRuleException("Ошибка закрывающего чека: $errorCode — ${resp["Message"]}")
            }
            true
        }

    /**
     * Get card list for a specific customer.
     * Reserved for SavedPaymentMethod enrichment and support tooling.
     * Currently unused — will be connected when card details display is needed.
     */
    fun getCardList(customerKey: String): List<TBankCardInfo> {
        val params = mapOf<String, Any?>(
            "TerminalKey" to props.terminalKey,
            "CustomerKey" to customerKey,
        )
        val token = signer.sign(params)
        val body = params + ("Token" to token)

        @Suppress("UNCHECKED_CAST")
        val resp = restClient.post()
            .uri("/v2/GetCardList")
            .body(body)
            .retrieve()
            .body(List::class.java) as? List<Map<String, Any?>> ?: return emptyList()

        return resp.map { card ->
            TBankCardInfo(
                cardId = card["CardId"]?.toString() ?: "",
                pan = card["Pan"]?.toString() ?: "",
                expDate = card["ExpDate"]?.toString() ?: "",
                rebillId = card["RebillId"]?.toString(),
                status = card["Status"]?.toString() ?: "",
            )
        }
    }

    // ── Internal helpers ──

    /**
     * 54-ФЗ Receipt → T-Bank wire format.
     *
     * - Email/Phone: T-Bank требует один из двух (ОФД отправляет чек).
     * - Taxation: per-terminal (не per-payment) — берём из props, fallback к receipt.taxation.
     * - Items: Name (≤128), Price/Amount в копейках, Quantity (decimal scale 3).
     *
     * См. https://www.tinkoff.ru/kassa/dev/payments/#section/Razrabotchikam/Onlajn-kassy
     */
    internal fun buildReceiptMap(receipt: Receipt): Map<String, Any?> = buildMap {
        receipt.email?.let { put("Email", it.take(64)) }
        receipt.phone?.let { put("Phone", it.take(64)) }
        // Taxation per-terminal: всегда берём из props (единый для мерчанта). Receipt.taxation
        // выставляется builder'ом из тех же props — это всегда match, props приоритетнее.
        put("Taxation", props.taxation.wireValue)
        // Payments.Electronic — для 54-ФЗ ОФД-чек ОБЯЗАН отражать способ оплаты
        // отдельно от состава. Все текущие потоки Qleex (FULL_CARD, deposit) идут
        // через карту → Electronic = сумма всех items. Без этого блока ОФД-чек
        // показывает суммы в составе но без разбивки наличные/безналичные, что
        // налоговая может счесть некомплектной отчётностью.
        // TODO(qx-fiscal-mixed-payments): когда добавится DEPOSIT_PLUS_CASH или
        //   другой mixed-payment поток — сюда нужно прокидывать раздельные
        //   значения Cash + Electronic, и Receipt должен нести этот split
        //   как поле (сейчас в модели его нет — все items суммируются как
        //   Electronic). Audit-2026-05-09 (T-Bank docs verification).
        val totalKopecks = receipt.items.sumOf { it.amountKopecks }
        put("Payments", mapOf("Electronic" to totalKopecks))
        put("Items", receipt.items.map { item ->
            // Defensive guard: T-Bank rejects items with PaymentObject=
            // agent_commission unless AgentSign + SupplierInfo are
            // also set on the item. Our fiscal model (V3.9 W3.9 part 2)
            // does NOT model those fields — Qleex doesn't operate as a
            // payment agent today. If a future flow ever sets
            // AGENT_COMMISSION, fail-fast here so the gap surfaces in
            // tests/staging instead of as a T-Bank 4xx in prod.
            require(item.paymentObject != ReceiptPaymentObject.AGENT_COMMISSION) {
                "AGENT_COMMISSION PaymentObject requires AgentSign + SupplierInfo " +
                    "(54-ФЗ tags 1222/1223/1226) — extend the fiscal model first " +
                    "if Qleex starts operating as a payment agent."
            }
            buildMap<String, Any?> {
                // Защита от control chars: T-Bank рендерит Name в ОФД-чек. Master может задать
                // вредоносный service.name; truncate уже в ReceiptItem.init, доп. убираем
                // перевод строки / tab / нулевые байты.
                put("Name", sanitizeReceiptName(item.name))
                put("Price", item.priceKopecks)
                // T-Bank spec defines Quantity as a decimal with up to
                // 3 fractional digits. Sending Int (`1`) is currently
                // accepted (T-Bank coerces), but BigDecimal.scale=3
                // matches the documented contract and is robust against
                // future tightening of T-Bank validation. Jackson
                // serialises BigDecimal as a JSON number `1.000`.
                put("Quantity", java.math.BigDecimal(item.quantity).setScale(3))
                put("Amount", item.amountKopecks)
                put("Tax", item.tax.wireValue)
                put("PaymentMethod", item.paymentMethod.wireValue)
                put("PaymentObject", item.paymentObject.wireValue)
            }
        })
    }

    /** Удаляет control chars / line breaks / null-bytes из Name перед отправкой в T-Bank. */
    private fun sanitizeReceiptName(name: String): String =
        name.replace(Regex("""[\p{Cntrl}<>"']"""), "").take(128)

    @Suppress("UNCHECKED_CAST")
    private fun callGetState(paymentId: String): Map<String, Any?> {
        val params = mapOf<String, Any?>(
            "TerminalKey" to props.terminalKey,
            "PaymentId" to paymentId,
        )
        val token = signer.sign(params)
        val body = params + ("Token" to token)

        return restClient.post()
            .uri("/v2/GetState")
            .body(body)
            .retrieve()
            .body(Map::class.java).asTBankMap()
    }

    /**
     * Map T-Bank raw status → internal ProviderPaymentStatus.
     *
     * Two-level: raw → ProviderPaymentStatus (4 values) → PaymentStatus (handled by callers).
     */
    // T-Bank documented statuses (developer.tbank.ru/eacq/api as of 2026-04):
    //   NEW, FORM_SHOWED, AUTHORIZING, AUTHORIZED, AUTH_FAIL, REJECTED,
    //   3DS_CHECKING, 3DS_CHECKED, CONFIRMING, CONFIRMED,
    //   REVERSING, REVERSED, REFUNDING, REFUNDED, PARTIAL_REFUNDED,
    //   CANCELED, DEADLINE_EXPIRED, ATTEMPTS_EXPIRED.
    //
    // `PARTIAL_REVERSED` is NOT in T-Bank's documented set — removed
    // from the mapping. If T-Bank ever sends it, fall through to
    // PENDING (safe — won't auto-mark a payment as terminal).
    internal fun mapStatus(rawStatus: String?): ProviderPaymentStatus = when (rawStatus) {
        "AUTHORIZED" -> ProviderPaymentStatus.WAITING_FOR_CAPTURE
        "CONFIRMING", "CONFIRMED" -> ProviderPaymentStatus.SUCCEEDED
        "CANCELED", "REVERSED", "REVERSING" -> ProviderPaymentStatus.CANCELED
        // ATTEMPTS_EXPIRED — terminal: card holder consumed all 3DS / CVV
        // attempts and T-Bank closed the payment session. Without this branch
        // we fell through to PENDING, leaving Booking.PaymentStatus stuck on
        // PENDING forever. Audit-2026-05-09 finding VB1 (BLOCKER).
        "REJECTED", "AUTH_FAIL", "DEADLINE_EXPIRED", "ATTEMPTS_EXPIRED" -> ProviderPaymentStatus.CANCELED
        "REFUNDED" -> ProviderPaymentStatus.CANCELED
        // PARTIAL_REFUNDED → payment is still alive (subsequent refund possible).
        "PARTIAL_REFUNDED" -> ProviderPaymentStatus.SUCCEEDED
        // Explicit transient mapping — without these `REFUNDING` would
        // fall to `else → PENDING` anyway, but the explicit branch
        // documents intent and prevents silent drift.
        "REFUNDING" -> ProviderPaymentStatus.PENDING
        // Intermediate: NEW, FORM_SHOWED, AUTHORIZING, 3DS_CHECKING, 3DS_CHECKED.
        else -> ProviderPaymentStatus.PENDING
    }

    private fun mapRefundStatus(rawStatus: String?): ProviderRefundStatus = when (rawStatus) {
        "REFUNDED", "REVERSED", "PARTIAL_REFUNDED" -> ProviderRefundStatus.SUCCEEDED
        "REJECTED", "AUTH_FAIL" -> ProviderRefundStatus.FAILED
        // Explicit transient: REFUNDING + REVERSING. Same defensive intent as mapStatus.
        "REFUNDING", "REVERSING" -> ProviderRefundStatus.PENDING
        else -> ProviderRefundStatus.PENDING
    }

    private fun mapOperationContext(context: OperationContext): String = when (context) {
        OperationContext.STANDARD -> "0"
        OperationContext.FIRST_CARD_SAVE -> "1"
        OperationContext.RETURNING_CUSTOMER -> "2"
        OperationContext.RECURRING -> "R"
        OperationContext.DELAYED_CHARGE -> "D"
        OperationContext.NO_SHOW -> "N"
    }

    /**
     * Blocking retry with linear backoff (500ms, 1s, 1.5s).
     * Intentionally blocking: runs in scheduler/async context, not request thread.
     * Total budget: max 3 attempts, max ~3s total sleep.
     */
    private fun <T> withRetry(maxAttempts: Int = 3, operation: String, block: () -> T): T {
        var lastEx: Exception? = null
        repeat(maxAttempts) { attempt ->
            try {
                return apiMetrics.record(com.qleex.analytics.telemetry.ExternalApiMetrics.Providers.TBANK, operation) { block() }
            } catch (e: com.qleex.common.exception.BusinessRuleException) {
                throw e // Client errors (4xx-equivalent) — don't retry
            } catch (e: io.github.resilience4j.circuitbreaker.CallNotPermittedException) {
                throw e // Circuit breaker open — don't retry
            } catch (e: Exception) {
                lastEx = e
                if (attempt < maxAttempts - 1) {
                    log.warn(
                        "T-Bank {}: attempt {}/{} failed: {}",
                        operation, attempt + 1, maxAttempts, e.message,
                    )
                    Thread.sleep(500L * (attempt + 1))
                }
            }
        }
        throw lastEx!!
    }
}

data class TBankCardInfo(
    val cardId: String,
    val pan: String,
    val expDate: String, // MMYY
    val rebillId: String?,
    val status: String,
) {
    val last4: String get() = pan.takeLast(4)
    val expiryMonth: Int? get() = expDate.take(2).toIntOrNull()
    val expiryYear: Int? get() = expDate.drop(2).toIntOrNull()?.let { 2000 + it }
}
