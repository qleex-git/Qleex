package com.qleex.payments.webhook

import tools.jackson.databind.ObjectMapper
import com.qleex.common.response.ApiResponse
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.provider.TBankSigner
import com.qleex.payments.provider.YooKassaProperties
import org.springframework.beans.factory.annotation.Autowired
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.security.ClientIpResolver
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/webhooks")
class WebhookController(
    private val webhookEventRepository: WebhookEventRepository,
    private val paymentRepository: PaymentRepository,
    private val cardBindingIntentRepository: CardBindingIntentRepository,
    private val yooKassaProperties: YooKassaProperties,
    private val tBankProperties: TBankProperties,
    private val tBankSigner: TBankSigner?,
    private val tBankNormalizer: TBankNotificationNormalizer,
    private val objectMapper: ObjectMapper,
    private val clientIpResolver: ClientIpResolver,
    @Value("\${app.payments.provider:STUB}") private val providerName: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private const val MAX_BODY_BYTES = 65_536

        /**
         * Only event types we process. Unknown types are silently acknowledged (200, no DB write)
         * so YooKassa does not retry them. This also prevents table pollution from future
         * YooKassa event types we haven't opted in to.
         */
        private val ALLOWED_EVENT_TYPES = setOf(
            "payment.succeeded",
            "payment.waiting_for_capture",
            "payment.canceled",
            "refund.succeeded",
            "payment_method.active",
        )
    }

    @PostMapping("/yookassa")
    fun handleYooKassa(
        request: HttpServletRequest,
        @RequestBody body: String,
    ): ResponseEntity<ApiResponse<*>> {
        val clientIp = clientIpResolver.resolve(request)

        // Check 1: Content-Type must be application/json — rejects non-JSON probes
        val contentType = request.contentType
        if (contentType == null || !contentType.startsWith(MediaType.APPLICATION_JSON_VALUE)) {
            log.warn("Webhook rejected: wrong Content-Type '{}' from {}", contentType, clientIp)
            return ResponseEntity.status(415).body(ApiResponse.error("Unsupported Media Type"))
        }

        val contentLength = request.contentLengthLong
        if (contentLength > MAX_BODY_BYTES) {
            log.warn("Webhook payload too large from {}: {} bytes", clientIp, contentLength)
            return ResponseEntity.status(413).body(ApiResponse.error("Payload too large"))
        }
        if (body.length > MAX_BODY_BYTES) {
            log.warn("Webhook payload too large from {} (body check): {} chars", clientIp, body.length)
            return ResponseEntity.status(413).body(ApiResponse.error("Payload too large"))
        }

        val isStub = providerName == "STUB"
        if (!isStub && !clientIpResolver.isInAnyCidr(clientIp, yooKassaProperties.webhookAllowedCidrs)) {
            log.warn("Webhook rejected from IP: {}", clientIp)
            return ResponseEntity.status(403).body(ApiResponse.error("Forbidden"))
        }

        val node = runCatching { objectMapper.readTree(body) }.getOrElse {
            log.warn("Invalid webhook payload from IP: {}", clientIp)
            return ResponseEntity.badRequest().body(ApiResponse.error("Invalid payload"))
        }

        @Suppress("DEPRECATION")
        val eventType = node.get("event")?.textValue()
            ?: return ResponseEntity.badRequest().body(ApiResponse.error("Missing event field"))
        @Suppress("DEPRECATION")
        val externalId = node.get("object")?.get("id")?.textValue()

        // Check 2: Event type allowlist — return 200 silently to avoid spurious YooKassa retries
        if (eventType !in ALLOWED_EVENT_TYPES) {
            log.debug("Webhook: ignoring unlisted event type '{}' from {}", eventType, clientIp)
            return ResponseEntity.ok(ApiResponse.success(Unit))
        }

        // Check 3: Phantom guard — externalId must match a known entity to prevent DB pollution
        // Skip for refund.succeeded: YooKassa sends refund_id in object.id, not payment_id
        if (externalId != null && eventType != "refund.succeeded") {
            val knownPayment = paymentRepository.findByExternalId(externalId) != null
            val knownBindingIntent = eventType == "payment_method.active"
                && cardBindingIntentRepository.findPendingByExternalPaymentId(externalId) != null
            if (!knownPayment && !knownBindingIntent) {
                log.warn(
                    "Webhook: externalId '{}' not found in payments or binding intents, discarding phantom event '{}'",
                    externalId, eventType
                )
                return ResponseEntity.ok(ApiResponse.success(Unit))
            }
        }

        try {
            webhookEventRepository.save(WebhookEvent("YOOKASSA", externalId, eventType, body))
            log.debug("Webhook saved: event={}, externalId={}", eventType, externalId)
        } catch (e: DataIntegrityViolationException) {
            // Duplicate delivery — YooKassa retried; we already have this event, safe to acknowledge
            log.info("Duplicate webhook ignored: event={}, externalId={}", eventType, externalId)
        }

        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    /**
     * T-Bank notification endpoint.
     *
     * Key differences from YooKassa:
     * - Token signature verification (not IP allowlist as primary)
     * - Flat payload (not nested event+object)
     * - Response: HTTP 200 + body exactly "OK"
     * - One-stage sends TWO notifications simultaneously (AUTHORIZED + CONFIRMED)
     */
    @PostMapping("/tbank")
    fun handleTBank(
        request: HttpServletRequest,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        val clientIp = clientIpResolver.resolve(request)

        // Content-Type check
        val contentType = request.contentType
        if (contentType == null || !contentType.startsWith(MediaType.APPLICATION_JSON_VALUE)) {
            log.warn("T-Bank webhook rejected: wrong Content-Type '{}' from {}", contentType, clientIp)
            return ResponseEntity.status(415).body("Unsupported Media Type")
        }

        // Size check
        if (body.length > MAX_BODY_BYTES) {
            log.warn("T-Bank webhook payload too large from {}: {} chars", clientIp, body.length)
            return ResponseEntity.status(413).body("Payload too large")
        }

        // Parse JSON
        @Suppress("UNCHECKED_CAST")
        val fields = runCatching {
            objectMapper.readValue(body, Map::class.java) as Map<String, Any?>
        }.getOrElse {
            log.warn("T-Bank webhook: invalid JSON from {}", clientIp)
            return ResponseEntity.badRequest().body("Invalid payload")
        }

        // Token signature verification (primary security measure)
        if (tBankSigner != null && !tBankSigner.verifyNotification(fields)) {
            log.warn("T-Bank webhook: Token verification failed from {}", clientIp)
            return ResponseEntity.status(403).body("Forbidden")
        }

        // Secondary: IP allowlist (if configured)
        if (tBankProperties.webhookAllowedIps.isNotEmpty()
            && !clientIpResolver.isInAnyCidr(clientIp, tBankProperties.webhookAllowedIps)) {
            log.warn("T-Bank webhook: IP {} not in allowlist (non-blocking, logged only)", clientIp)
            // Non-blocking: Token is primary, IP is secondary. Just log.
        }

        // Normalize
        val notification = tBankNormalizer.normalize(fields)
        if (notification == null) {
            log.warn("T-Bank webhook: failed to normalize payload from {}", clientIp)
            return ResponseEntity.ok("OK")  // Acknowledge to prevent retry
        }

        val eventType = tBankNormalizer.mapEventType(notification.status)
        val externalId = notification.paymentId.toString()

        // Phantom guard: PaymentId must match a known payment
        val knownPayment = paymentRepository.findByExternalId(externalId) != null
        if (!knownPayment) {
            // Try lookup by OrderId → idempotencyKey fallback
            val knownByOrderId = notification.orderId.isNotBlank()
                && paymentRepository.findByIdempotencyKey(
                    runCatching { java.util.UUID.fromString(notification.orderId) }.getOrNull()
                ) != null
            if (!knownByOrderId) {
                log.warn(
                    "T-Bank webhook: PaymentId '{}' / OrderId '{}' not found, discarding event '{}'",
                    externalId, notification.orderId, eventType,
                )
                return ResponseEntity.ok("OK")
            }
        }

        try {
            webhookEventRepository.save(WebhookEvent("TBANK", externalId, eventType, body))
            log.debug("T-Bank webhook saved: event={}, paymentId={}", eventType, externalId)
        } catch (e: DataIntegrityViolationException) {
            log.info("T-Bank duplicate webhook ignored: event={}, paymentId={}", eventType, externalId)
        }

        // T-Bank requires HTTP 200 + body exactly "OK"
        return ResponseEntity.ok("OK")
    }
}
