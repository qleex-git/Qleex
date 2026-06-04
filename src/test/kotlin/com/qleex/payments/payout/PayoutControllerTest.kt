package com.qleex.payments.payout

import com.qleex.TestSecurityArgumentResolver
import com.qleex.WithMockQleeUser
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.payments.enums.PayoutMethod
import com.qleex.payments.payout.dto.PayoutDto
import com.qleex.payments.payout.dto.PayoutSettingsDto
import com.qleex.payments.payout.dto.PayoutSummaryDto
import com.qleex.payments.payout.enums.PayoutFlowType
import com.qleex.payments.payout.enums.PayoutStatus
import com.qleex.payments.payout.enums.VerificationStatus
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.util.UUID

@WebMvcTest(PayoutController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class PayoutControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var payoutService: PayoutService

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var paymentsFlag: com.qleex.payments.PaymentsFeatureFlag

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private fun stubMasterProfile() {
        val master = MasterProfile(
            user = testUser(role = Role.MASTER),
            displayName = "Test",
            city = "Екатеринбург",
        )
        val field = MasterProfile::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(master, masterId)
        whenever(masterProfileService.getMasterProfileByUser(any())).thenReturn(master)
    }

    private fun samplePayoutDto() = PayoutDto(
        id = UUID.randomUUID(),
        paymentId = UUID.randomUUID(),
        grossAmountKopecks = 200000,
        grossAmount = 2000,
        platformFeeKopecks = 20000,
        platformFee = 200,
        netAmountKopecks = 180000,
        netAmount = 1800,
        status = PayoutStatus.SUCCEEDED,
        flowType = PayoutFlowType.BANK_TRANSFER,
        availableAt = Instant.now(),
        scheduledAt = Instant.now(),
        processedAt = Instant.now(),
        attemptNo = 1,
        errorMessage = null,
        createdAt = Instant.now(),
    )

    @Test
    @WithMockQleeUser(role = Role.MASTER)
    fun `GET payouts returns paginated list`() {
        stubMasterProfile()
        val page = PageImpl(listOf(samplePayoutDto()))
        whenever(payoutService.getPayoutsForMaster(eq(masterId), any(), any())).thenReturn(page)

        mockMvc.get("/api/v1/app/masters/me/payouts") {
            param("page", "0")
            param("size", "20")
        }.andExpect {
            status { isOk() }
            jsonPath("$.success") { value(true) }
        }
    }

    @Test
    @WithMockQleeUser(role = Role.MASTER)
    fun `GET payouts summary returns summary`() {
        stubMasterProfile()
        whenever(payoutService.getPayoutSummary(masterId)).thenReturn(
            PayoutSummaryDto(
                pendingAmountKopecks = 180000,
                pendingAmount = 1800,
                paidAmountKopecks = 360000,
                paidAmount = 3600,
                lastPayoutAt = Instant.now(),
                nextEligibleAt = null,
            ),
        )

        mockMvc.get("/api/v1/app/masters/me/payouts/summary")
            .andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.paidAmount") { value(3600) }
            }
    }

    @Test
    @WithMockQleeUser(role = Role.MASTER)
    fun `GET payout-settings returns settings`() {
        stubMasterProfile()
        whenever(payoutService.getPayoutSettings(masterId)).thenReturn(
            PayoutSettingsDto(
                method = PayoutMethod.CARD,
                maskedCard = "**** **** **** 1234",
                maskedAccount = null,
                maskedPhone = null,
                maskedInn = null,
                bik = null,
                isSelfEmployed = false,
                verificationStatus = VerificationStatus.VERIFIED,
                verifiedAt = Instant.now(),
                verificationError = null,
            ),
        )

        mockMvc.get("/api/v1/app/masters/me/payout-settings")
            .andExpect {
                status { isOk() }
                jsonPath("$.data.maskedCard") { value("**** **** **** 1234") }
            }
    }

    @Test
    @WithMockQleeUser(role = Role.CLIENT)
    fun `GET payouts forbidden for CLIENT`() {
        mockMvc.get("/api/v1/app/masters/me/payouts")
            .andExpect {
                status { isForbidden() }
            }
    }

    @Test
    @WithMockQleeUser(role = Role.MASTER)
    fun `POST validate returns success for valid settings`() {
        stubMasterProfile()
        whenever(payoutService.validateSettingsDto(any())).thenReturn(emptyList())

        mockMvc.post("/api/v1/app/masters/me/payout-settings/validate") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"method":"CARD","cardNumber":"1234567890123456","isSelfEmployed":false}"""
        }.andExpect {
            status { isOk() }
        }
    }
}
