package com.qleex.payments.payout

import com.qleex.TestSecurityArgumentResolver
import com.qleex.WithMockQleeUser
import com.qleex.audit.AdminAuditService
import com.qleex.payments.enums.PayoutMethod
import com.qleex.payments.payout.dto.PayoutSettingsDto
import com.qleex.payments.payout.enums.VerificationStatus
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.util.UUID

@WebMvcTest(PayoutAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class PayoutAdminControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var payoutService: PayoutService

    @MockitoBean lateinit var adminAuditService: AdminAuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    @Test
    @WithMockQleeUser(role = Role.FINANCE)
    fun `GET payout-settings returns settings for FINANCE`() {
        whenever(payoutService.getPayoutSettings(masterId)).thenReturn(
            PayoutSettingsDto(
                method = PayoutMethod.CARD,
                maskedCard = "**** 1234",
                maskedAccount = null,
                maskedPhone = null,
                maskedInn = null,
                bik = null,
                isSelfEmployed = false,
                verificationStatus = VerificationStatus.VERIFIED,
                verifiedAt = Instant.parse("2025-06-01T12:00:00Z"),
                verificationError = null,
            ),
        )

        mockMvc.get("/api/v1/admin/payouts/masters/$masterId/payout-settings")
            .andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.maskedCard") { value("**** 1234") }
                jsonPath("$.data.verificationStatus") { value("VERIFIED") }
            }
    }

    @Test
    @WithMockQleeUser(role = Role.FINANCE)
    fun `GET payout-settings returns null when no settings`() {
        whenever(payoutService.getPayoutSettings(masterId)).thenReturn(null)

        mockMvc.get("/api/v1/admin/payouts/masters/$masterId/payout-settings")
            .andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data") { doesNotExist() }
            }
    }

    @Test
    @WithMockQleeUser(role = Role.FINANCE)
    fun `GET payout-settings logs sensitive read`() {
        whenever(payoutService.getPayoutSettings(masterId)).thenReturn(null)

        mockMvc.get("/api/v1/admin/payouts/masters/$masterId/payout-settings")
            .andExpect { status { isOk() } }

        verify(adminAuditService).logSensitiveRead(
            action = eq("VIEW_PAYOUT_SETTINGS"),
            actor = any(),
            request = any(),
            entityType = eq("PAYOUT_SETTINGS"),
            entityId = eq(masterId.toString()),
        )
    }

    @Test
    @WithMockQleeUser(role = Role.SUPPORT)
    fun `GET payout-settings returns 403 for SUPPORT`() {
        mockMvc.get("/api/v1/admin/payouts/masters/$masterId/payout-settings")
            .andExpect {
                status { isForbidden() }
            }
    }
}
