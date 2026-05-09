package com.qleex.payments.webhook

import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.provider.TBankSigner
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.security.ClientIpResolver
import io.micrometer.core.instrument.MeterRegistry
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
import tools.jackson.databind.ObjectMapper

@RestController
@RequestMapping("/api/v1/webhooks")
class WebhookController(
    private val webhookEventRepository: WebhookEventRepository,
    private val paymentRepository: PaymentRepository,
    private val cardBindingIntentRepository: CardBindingIntentRepository,
    private val tBankProperties: TBankProperties,
    private val tBankSigner: TBankSigner?,
    private val tBankNormalizer: TBankNotificationNormalizer,
    private val objectMapper: ObjectMapper,
    private val clientIpResolver: ClientIpResolver,
    private val meterRegistry: MeterRegistry,
    private val paymentsFlag: PaymentsFeatureFlag,
    @Value("\${app.payments.provider:STUB}") private val providerName: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private const val MAX_BODY_BYTES = 65_536
    }

    /**
     * T-Bank notification endpoint.
     *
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

        // Payments-disabled fast-path. Placed AFTER cheap shape checks so abusive
        // payloads still get rejected with the correct status code (415/413),
        // but BEFORE signature verification — when the rail is off we don't
        // process anything and don't want to keep T-Bank's signing secret
        // hot-path alive. T-Bank requires HTTP 200 + body "OK" or it will retry
        // for hours; counter lets ops alert on unexpected traffic.
        if (!paymentsFlag.isEnabled) {
            log.warn("T-Bank webhook ignored: payments disabled (provider={}), from {}", providerName, clientIp)
            meterRegistry.counter("payments.webhook.ignored_disabled", "provider", "TBANK").increment()
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("OK")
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
        if (tBankSigner == null) {
            log.warn("T-Bank webhook rejected: signature verifier not configured (provider={}), from {}", providerName, clientIp)
            return ResponseEntity.status(403).body("Forbidden")
        }
        if (!tBankSigner.verifyNotification(fields)) {
            log.warn("T-Bank webhook: Token verification failed from {}", clientIp)
            return ResponseEntity.status(403).body("Forbidden")
        }

        // Secondary: IP allowlist (if configured). Non-blocking by design —
        // T-Bank's own docs (developer.tbank.ru/eacq/intro/developer/notification)
        // direct integrators to verify the Token first and treat the
        // "external networks" list as informational rather than authoritative.
        // Their egress CIDR set can change without notice; promoting a
        // mismatch to a hard reject would drop legitimate production
        // notifications during network reconfigurations. Instead we emit a
        // metric counter so ops can alert on abnormal mismatch rates
        // without breaking the webhook contract.
        if (tBankProperties.webhookAllowedIps.isNotEmpty() &&
            !clientIpResolver.isInAnyCidr(clientIp, tBankProperties.webhookAllowedIps)) {
            log.warn("T-Bank webhook: IP {} not in allowlist (non-blocking, logged only)", clientIp)
            meterRegistry.counter("payments.webhook.ip_mismatch", "provider", "TBANK").increment()
        }

        // Normalize
        val notification = tBankNormalizer.normalize(fields)
        if (notification == null) {
            log.warn("T-Bank webhook: failed to normalize payload from {}", clientIp)
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("OK")  // Acknowledge to prevent retry
        }

        val eventType = tBankNormalizer.mapEventType(notification.status)
        val externalId = notification.paymentId.toString()

        // Phantom guard: PaymentId must match a known payment
        val knownPayment = paymentRepository.findByExternalId(externalId) != null
        if (!knownPayment) {
            // Try lookup by OrderId → idempotencyKey fallback
            val knownByOrderId = notification.orderId.isNotBlank() &&
                paymentRepository.findByIdempotencyKey(
                    runCatching { java.util.UUID.fromString(notification.orderId) }.getOrNull()
                ) != null
            if (!knownByOrderId) {
                log.warn(
                    "T-Bank webhook: PaymentId '{}' / OrderId '{}' not found, discarding event '{}'",
                    externalId, notification.orderId, eventType,
                )
                return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("OK")
            }
        }

        try {
            webhookEventRepository.save(WebhookEvent("TBANK", externalId, eventType, body))
            log.debug("T-Bank webhook saved: event={}, paymentId={}", eventType, externalId)
        } catch (e: DataIntegrityViolationException) {
            log.info("T-Bank duplicate webhook ignored: event={}, paymentId={}", eventType, externalId)
        }

        // T-Bank requires HTTP 200 + body exactly "OK"
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("OK")
    }
}
