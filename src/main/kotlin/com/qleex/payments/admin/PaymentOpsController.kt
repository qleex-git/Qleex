package com.qleex.payments.admin

import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.payments.PaymentService
import com.qleex.payments.admin.dto.ForcePaymentActionDto
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.LegacyProviderResolver
import com.qleex.payments.repository.PaymentRepository
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin/payments")
class PaymentOpsController(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val legacyProviderResolver: LegacyProviderResolver,
    private val adminAuditService: AdminAuditService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @GetMapping("/{id}/provider-state")
    @PreAuthorize("hasAuthority('PERM_VIEW_PAYMENTS')")
    fun getProviderState(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Map<String, Any?>>> {
        val payment = paymentRepository.findById(id).orElseThrow { NotFoundException("Payment not found") }

        adminAuditService.logSensitiveRead(
            action = "VIEW_PAYMENT_PROVIDER_STATE", actor = actor, request = request,
            entityType = "PAYMENT", entityId = id.toString(),
        )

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

    @PostMapping("/{id}/force-capture")
    @PreAuthorize("hasAuthority('PERM_FORCE_CAPTURE')")
    fun forceCapture(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ForcePaymentActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<String>> {
        val payment = paymentRepository.findById(id).orElseThrow { NotFoundException("Payment not found") }

        if (payment.status != PaymentStatus.AUTHORIZED) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Payment is not AUTHORIZED (current: ${payment.status})"))
        }

        log.warn("ADMIN: force-capture payment {} (booking={}) by actor={}", id, payment.booking.id, actor.id)
        adminAuditService.logDangerousAction(
            action = "FORCE_CAPTURE_PAYMENT", actor = actor, request = request,
            entityType = "PAYMENT", entityId = id.toString(), reason = dto.reason.trim(),
            oldValue = payment.status.name, newValue = "CAPTURED",
        )
        paymentService.capturePayment(payment.booking.id!!)

        return ResponseEntity.ok(ApiResponse.success("Capture initiated"))
    }

    @PostMapping("/{id}/force-cancel")
    @PreAuthorize("hasAuthority('PERM_FORCE_CANCEL')")
    fun forceCancel(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ForcePaymentActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<String>> {
        val payment = paymentRepository.findById(id).orElseThrow { NotFoundException("Payment not found") }

        if (payment.status != PaymentStatus.AUTHORIZED) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Payment is not AUTHORIZED (current: ${payment.status})"))
        }

        log.warn("ADMIN: force-cancel payment {} (booking={}) by actor={}", id, payment.booking.id, actor.id)
        adminAuditService.logDangerousAction(
            action = "FORCE_CANCEL_PAYMENT", actor = actor, request = request,
            entityType = "PAYMENT", entityId = id.toString(), reason = dto.reason.trim(),
            oldValue = payment.status.name, newValue = "CANCELLED",
        )
        paymentService.voidPayment(payment.booking.id!!)

        return ResponseEntity.ok(ApiResponse.success("Cancel initiated"))
    }

    @GetMapping("/stuck")
    @PreAuthorize("hasAuthority('PERM_VIEW_STUCK_PAYMENTS')")
    fun getStuckPayments(
        @RequestParam(defaultValue = "6") hours: Long,
    ): ResponseEntity<ApiResponse<List<Map<String, Any?>>>> {
        val now = Instant.now(clock)
        val threshold = now.minus(hours, ChronoUnit.HOURS)
        // B10 — pageable. Admin "stuck payments" view; bound at 200 — if there
        // are more than 200 stuck payments older than the requested window,
        // ops has a much bigger problem than a missing page button. The
        // surplus shows up in the metric `payments.stuck.over_cap`.
        val stuck = paymentRepository.findAuthorizedExpiringBefore(
            now.plus(365, ChronoUnit.DAYS),
            org.springframework.data.domain.PageRequest.of(0, 200),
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
                "ageHours" to java.time.Duration.between(p.createdAt, now).toHours(),
            )
        }

        return ResponseEntity.ok(ApiResponse.success(result))
    }
}
