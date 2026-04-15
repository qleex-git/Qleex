package com.qleex.payments

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.payments.dto.BindCardResponseDto
import com.qleex.payments.dto.BindingStatusDto
import com.qleex.payments.dto.SavedPaymentMethodDto
import com.qleex.payments.dto.TrustedDeviceDto
import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/cards")
class SavedPaymentMethodController(
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val deviceTrustService: DeviceTrustService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val clientIpResolver: ClientIpResolver,
) {
    private fun requirePaymentsEnabled() {
        if (!paymentFlowProperties.enabled) throw BusinessRuleException("Платежи временно отключены")
    }

    @GetMapping
    fun listCards(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<SavedPaymentMethodDto>>> =
        ResponseEntity.ok(ApiResponse.success(savedPaymentMethodService.listForUser(user.id!!)))

    @PostMapping("/bind")
    fun bindCard(
        @AuthenticationPrincipal user: User,
        @RequestHeader("X-Device-Id", required = false) deviceId: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<BindCardResponseDto>> {
        requirePaymentsEnabled()
        val result = savedPaymentMethodService.initiateBinding(
            user = user,
            deviceId = deviceId,
            ip = clientIpResolver.resolve(request),
            ua = request.getHeader("User-Agent"),
        )
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @GetMapping("/bind/{intentId}/status")
    fun getBindingStatus(
        @AuthenticationPrincipal user: User,
        @PathVariable intentId: UUID,
    ): ResponseEntity<ApiResponse<BindingStatusDto>> =
        ResponseEntity.ok(ApiResponse.success(savedPaymentMethodService.getBindingStatus(user.id!!, intentId)))

    @PutMapping("/{methodId}/default")
    fun setDefault(
        @AuthenticationPrincipal user: User,
        @PathVariable methodId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        savedPaymentMethodService.setDefault(user.id!!, methodId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @DeleteMapping("/{methodId}")
    fun deactivateCard(
        @AuthenticationPrincipal user: User,
        @PathVariable methodId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        savedPaymentMethodService.deactivate(user.id!!, methodId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @GetMapping("/devices")
    fun listDevices(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<TrustedDeviceDto>>> =
        ResponseEntity.ok(ApiResponse.success(deviceTrustService.getDevicesForUser(user.id!!)))

    @DeleteMapping("/devices/{deviceId}")
    fun revokeDevice(
        @AuthenticationPrincipal user: User,
        @PathVariable deviceId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        val devices = deviceTrustService.getDevicesForUser(user.id!!)
        val device = devices.find { it.id == deviceId }
            ?: return ResponseEntity.ok(ApiResponse.success(null))
        deviceTrustService.revokeDevice(
            user.id!!,
            device.deviceId,
            com.qleex.payments.enums.DeviceRevokedReason.USER_REQUEST,
        )
        return ResponseEntity.ok(ApiResponse.success(null))
    }
}
