package com.qleex.payments.webhook

import tools.jackson.databind.ObjectMapper
import com.qleex.common.response.ApiResponse
import com.qleex.payments.provider.YooKassaProperties
import com.qleex.payments.repository.PaymentRepository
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
import java.net.InetAddress

@RestController
@RequestMapping("/api/v1/webhooks")
class WebhookController(
    private val webhookEventRepository: WebhookEventRepository,
    private val paymentRepository: PaymentRepository,
    private val yooKassaProperties: YooKassaProperties,
    private val objectMapper: ObjectMapper,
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
            "payment.canceled",
            "refund.succeeded",
        )
    }

    @PostMapping("/yookassa")
    fun handleYooKassa(
        request: HttpServletRequest,
        @RequestBody body: String,
    ): ResponseEntity<ApiResponse<*>> {
        val clientIp = resolveClientIp(request)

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
        if (!isStub && !isAllowedIp(clientIp, yooKassaProperties.webhookAllowedCidrs)) {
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

        // Check 3: Phantom guard — externalId must match a known payment to prevent DB pollution
        // Skip for refund.succeeded: YooKassa sends refund_id in object.id, not payment_id
        if (externalId != null
            && eventType != "refund.succeeded"
            && paymentRepository.findByExternalId(externalId) == null
        ) {
            log.warn(
                "Webhook: externalId '{}' not in payments table, discarding phantom event '{}'",
                externalId, eventType
            )
            return ResponseEntity.ok(ApiResponse.success(Unit))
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
     * Resolves the real client IP.
     *
     * If the TCP connection comes from a private/loopback IP (i.e., we're behind a reverse proxy
     * or in a k8s cluster), we trust X-Forwarded-For and extract the first non-private IP.
     * Otherwise we use remoteAddr directly — XFF cannot be spoofed from a direct connection.
     */
    private fun resolveClientIp(request: HttpServletRequest): String {
        val remoteAddr = request.remoteAddr
        return if (isPrivateOrLoopback(remoteAddr)) {
            // Behind proxy — find first public IP in XFF chain
            val xff = request.getHeader("X-Forwarded-For")
            xff?.split(",")?.map { it.trim() }?.firstOrNull { !isPrivateOrLoopback(it) }
                ?: remoteAddr
        } else {
            // Direct TCP connection — use it; XFF cannot be trusted
            remoteAddr
        }
    }

    private fun isPrivateOrLoopback(ip: String): Boolean {
        val addr = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return false
        return addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
    }

    private fun isAllowedIp(ip: String, cidrs: List<String>): Boolean {
        val addr = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return false
        return cidrs.any { cidr ->
            runCatching {
                val parts = cidr.split("/")
                val network = InetAddress.getByName(parts[0])
                val prefix = parts.getOrNull(1)?.toInt() ?: 32
                isInCidr(addr, network, prefix)
            }.getOrDefault(false)
        }
    }

    private fun isInCidr(addr: InetAddress, network: InetAddress, prefix: Int): Boolean {
        val addrBytes = addr.address
        val netBytes = network.address
        if (addrBytes.size != netBytes.size) return false

        val fullBytes = prefix / 8
        val remainBits = prefix % 8

        for (i in 0 until fullBytes) {
            if (addrBytes[i] != netBytes[i]) return false
        }
        if (remainBits > 0 && fullBytes < addrBytes.size) {
            val mask = (0xFF shl (8 - remainBits)) and 0xFF
            if ((addrBytes[fullBytes].toInt() and mask) != (netBytes[fullBytes].toInt() and mask)) return false
        }
        return true
    }
}
