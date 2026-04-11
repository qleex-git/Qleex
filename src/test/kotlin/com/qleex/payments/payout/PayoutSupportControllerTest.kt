package com.qleex.payments.payout

import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.payments.payout.dto.PayoutDto
import com.qleex.payments.payout.enums.PayoutFlowType
import com.qleex.payments.payout.enums.PayoutStatus
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(PayoutSupportController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class PayoutSupportControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var payoutService: PayoutService

    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    private val supportUserId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    @Test
    fun `GET payouts forwards filters to service`() {
        whenever(payoutService.getPayoutsForSupport(anyOrNull(), anyOrNull(), any())).thenReturn(PageImpl(emptyList()))

        mockMvc.perform(
            get("/api/v1/support/payouts")
                .param("masterId", masterId.toString())
                .with(mockUser(role = Role.SUPPORT, userId = supportUserId)),
        ).andExpect(status().isOk)

        verify(payoutService).getPayoutsForSupport(eq(masterId), anyOrNull(), any())
    }

    @Test
    fun `GET payouts works without filter parameters`() {
        whenever(payoutService.getPayoutsForSupport(anyOrNull(), anyOrNull(), any())).thenReturn(PageImpl(emptyList()))

        mockMvc.perform(
            get("/api/v1/support/payouts").with(mockUser(role = Role.SUPPORT, userId = supportUserId)),
        ).andExpect(status().isOk)
    }

    @Test
    fun `GET payouts requires PERM_VIEW_PAYOUTS - CLIENT denied`() {
        mockMvc.perform(
            get("/api/v1/support/payouts").with(mockUser(role = Role.CLIENT)),
        ).andExpect(status().isForbidden)
    }
}
