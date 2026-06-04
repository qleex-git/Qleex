package com.qleex.payments

import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.payments.dto.BindCardResponseDto
import com.qleex.payments.dto.BindingStatusDto
import com.qleex.payments.dto.SavedPaymentMethodDto
import com.qleex.payments.dto.TrustedDeviceDto
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(SavedPaymentMethodController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class SavedPaymentMethodControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var savedPaymentMethodService: SavedPaymentMethodService

    @MockitoBean lateinit var deviceTrustService: DeviceTrustService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var clientIpResolver: com.qleex.security.ClientIpResolver

    @MockitoBean lateinit var paymentsFlag: com.qleex.payments.PaymentsFeatureFlag

    // Mock default: paymentsFlag.require() is a no-op (Unit return), so endpoints
    // pass the gate. Tests that need the disabled path can stub require() to throw.

    private val methodId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val intentId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val deviceUuid = UUID.fromString("00000000-0000-0000-0000-000000000003")

    @Test
    fun `GET cards returns list`() {
        val dto = SavedPaymentMethodDto(
            id = methodId,
            paymentMethodType = "BANK_CARD",
            cardType = "Visa",
            cardLast4 = "4242",
            cardExpiryMonth = 12,
            cardExpiryYear = 2030,
            isDefault = true,
            lastUsedAt = null,
            createdAt = Instant.now(),
        )
        whenever(savedPaymentMethodService.listForUser(any())).thenReturn(listOf(dto))

        mockMvc.perform(
            get("/api/v1/app/cards")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].cardLast4").value("4242"))
    }

    @Test
    fun `POST bind initiates card binding`() {
        val dto = BindCardResponseDto(
            intentId = intentId,
            confirmationUrl = "https://securepay.tinkoff.ru/bind",
        )
        whenever(savedPaymentMethodService.initiateBinding(any(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(dto)

        mockMvc.perform(
            post("/api/v1/app/cards/bind")
                .header("X-Device-Id", "dev-1")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
    }

    @Test
    fun `GET bind status returns status`() {
        val dto = BindingStatusDto(
            intentId = intentId,
            status = "COMPLETED",
            savedPaymentMethodId = methodId,
        )
        whenever(savedPaymentMethodService.getBindingStatus(any(), eq(intentId))).thenReturn(dto)

        mockMvc.perform(
            get("/api/v1/app/cards/bind/$intentId/status")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.status").value("COMPLETED"))
    }

    @Test
    fun `PUT default sets default card`() {
        mockMvc.perform(
            put("/api/v1/app/cards/$methodId/default")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(savedPaymentMethodService).setDefault(any(), eq(methodId))
    }

    @Test
    fun `DELETE card deactivates`() {
        mockMvc.perform(
            delete("/api/v1/app/cards/$methodId")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(savedPaymentMethodService).deactivate(any(), eq(methodId), any())
    }

    @Test
    fun `GET devices returns list`() {
        val dto = TrustedDeviceDto(
            id = deviceUuid,
            deviceId = "dev-1",
            platform = "WEB",
            deviceName = null,
            trustStatus = "TRUSTED",
            trustedAt = Instant.now(),
            trustExpiresAt = Instant.now().plusSeconds(86400 * 90),
            lastSeenAt = Instant.now(),
            createdAt = Instant.now(),
        )
        whenever(deviceTrustService.getDevicesForUser(any())).thenReturn(listOf(dto))

        mockMvc.perform(
            get("/api/v1/app/cards/devices")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].deviceId").value("dev-1"))
    }

    @Test
    fun `DELETE device revokes`() {
        val dto = TrustedDeviceDto(
            id = deviceUuid,
            deviceId = "dev-1",
            platform = "WEB",
            deviceName = null,
            trustStatus = "TRUSTED",
            trustedAt = Instant.now(),
            trustExpiresAt = Instant.now().plusSeconds(86400 * 90),
            lastSeenAt = Instant.now(),
            createdAt = Instant.now(),
        )
        whenever(deviceTrustService.getDevicesForUser(any())).thenReturn(listOf(dto))

        mockMvc.perform(
            delete("/api/v1/app/cards/devices/$deviceUuid")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(deviceTrustService).revokeDevice(
            any(),
            eq("dev-1"),
            eq(com.qleex.payments.enums.DeviceRevokedReason.USER_REQUEST),
        )
    }

    @Test
    fun `DELETE device silently succeeds when device not found`() {
        whenever(deviceTrustService.getDevicesForUser(any())).thenReturn(emptyList())

        mockMvc.perform(
            delete("/api/v1/app/cards/devices/$deviceUuid")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(deviceTrustService, never()).revokeDevice(any(), any(), any())
    }
}
