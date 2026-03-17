package com.qleex.payments.admin

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.payments.PaymentService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.LegacyProviderResolver
import com.qleex.payments.repository.PaymentRepository
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Admin-only endpoints for payment operations.
 * Manual GetState, force Confirm/Cancel, stuck payment report.
 */
@RestController
@RequestMapping("/api/v1/admin/payments")
class PaymentOpsController(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val legacyProviderResolver: LegacyProviderResolver,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Get raw provider state for a payment.
     */
    @GetMapping("/{id}/provider-state")
    fun getProviderState(@PathVariable id: UUID): ResponseEntity<ApiResponse<Map<String, Any?>>> {
        val payment = paymentRepository.findById(id).orElseThrow { NotFoundException("Payment not found") }
        val externalId = payment.externalId ?: return ResponseEntity.ok(
            ApiResponse.success(mapOf("status" to "NO_EXTERNAL_ID", "localStatus" to payment.status.name))
        )

        val port = legacyProviderResolver.resolve(payment.provider)
        val details = port.getPaymentDetails(externalId)

        return ResponseEntity.ok(ApiResponse.success(mapOf(
            "paymentId" to id,
            "externalId" to externalId,
            "provider" to payment.provider.name,
            "localStatus" to payment.status.name,
            "providerStatus" to details.status.name,
            "providerRawStatus" to payment.providerRawStatus,
            "providerLastErrorCode" to payment.providerLastErrorCode,
            "amountKopecks" to details.amountKopecks,
            "holdExpiresAt" to payment.holdExpiresAt?.toString(),
        )))
    }

    /**
     * Force capture an AUTHORIZED payment (emergency).
     */
    @PostMapping("/{id}/force-capture")
    fun forceCapture(@PathVariable id: UUID): ResponseEntity<ApiResponse<String>> {
        val payment = paymentRepository.findById(id).orElseThrow { NotFoundException("Payment not found") }

        if (payment.status != PaymentStatus.AUTHORIZED) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Payment is not AUTHORIZED (current: ${payment.status})"))
        }

        log.warn("ADMIN: force-capture payment {} (booking={})", id, payment.booking.id)
        paymentService.capturePayment(payment.booking.id!!)

        return ResponseEntity.ok(ApiResponse.success("Capture initiated"))
    }

    /**
     * Force cancel/void an AUTHORIZED payment (emergency).
     */
    @PostMapping("/{id}/force-cancel")
    fun forceCancel(@PathVariable id: UUID): ResponseEntity<ApiResponse<String>> {
        val payment = paymentRepository.findById(id).orElseThrow { NotFoundException("Payment not found") }

        if (payment.status != PaymentStatus.AUTHORIZED) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Payment is not AUTHORIZED (current: ${payment.status})"))
        }

        log.warn("ADMIN: force-cancel payment {} (booking={})", id, payment.booking.id)
        paymentService.voidPayment(payment.booking.id!!)

        return ResponseEntity.ok(ApiResponse.success("Cancel initiated"))
    }

    /**
     * List stuck AUTHORIZED payments older than N hours.
     */
    @GetMapping("/stuck")
    fun getStuckPayments(
        @RequestParam(defaultValue = "6") hours: Long,
    ): ResponseEntity<ApiResponse<List<Map<String, Any?>>>> {
        val threshold = Instant.now().minus(hours, ChronoUnit.HOURS)
        val stuck = paymentRepository.findAuthorizedExpiringBefore(
            Instant.now().plus(365, ChronoUnit.DAYS) // Far future = get all AUTHORIZED
        ).filter { it.createdAt.isBefore(threshold) }

        val result = stuck.map { p ->
            mapOf(
                "paymentId" to p.id,
                "bookingId" to p.booking.id,
                "externalId" to p.externalId,
                "provider" to p.provider.name,
                "amountKopecks" to p.amountKopecks,
                "createdAt" to p.createdAt.toString(),
                "holdExpiresAt" to p.holdExpiresAt?.toString(),
                "providerRawStatus" to p.providerRawStatus,
                "ageHours" to java.time.Duration.between(p.createdAt, Instant.now()).toHours(),
            )
        }

        return ResponseEntity.ok(ApiResponse.success(result))
    }
}
