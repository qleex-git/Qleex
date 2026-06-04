package com.qleex.promo

import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.dto.PromoValidationResultDto
import com.qleex.promo.dto.UserPromoCodeDto
import com.qleex.promo.enums.PromoCodeType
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
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.util.UUID

@WebMvcTest(PromoCodeController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class PromoCodeControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var promoCodeService: PromoCodeService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    @Test
    fun `POST validate forwards to service and returns result`() {
        val expected = PromoValidationResultDto(valid = true, code = "SUMMER", discountRubles = 100)
        whenever(promoCodeService.validate(eq(userId), eq("SUMMER"), eq(serviceId), eq(masterId), anyOrNull(), anyOrNull()))
            .thenReturn(expected)
        val body = ObjectMapper().writeValueAsString(
            mapOf("code" to "SUMMER", "serviceId" to serviceId, "masterId" to masterId, "paymentMode" to "FULL_CARD"),
        )

        mockMvc.perform(
            post("/api/v1/app/promo-codes/validate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.CLIENT, userId = userId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.valid").value(true))
            .andExpect(jsonPath("$.data.discountRubles").value(100))
    }

    @Test
    fun `POST validate rejects empty code`() {
        val body = ObjectMapper().writeValueAsString(
            mapOf("code" to "", "serviceId" to serviceId, "masterId" to masterId),
        )

        mockMvc.perform(
            post("/api/v1/app/promo-codes/validate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.CLIENT, userId = userId)),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `GET best returns best promo for user`() {
        val expected = PromoValidationResultDto(valid = true, code = "BEST", discountRubles = 200)
        whenever(promoCodeService.getBestForUser(eq(userId), eq(serviceId), eq(masterId), eq(PaymentMode.FULL_CARD)))
            .thenReturn(expected)

        mockMvc.perform(
            get("/api/v1/app/promo-codes/best")
                .param("serviceId", serviceId.toString())
                .param("masterId", masterId.toString())
                .with(mockUser(role = Role.CLIENT, userId = userId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.code").value("BEST"))
    }

    @Test
    fun `GET best defaults paymentMode to FULL_CARD`() {
        whenever(promoCodeService.getBestForUser(any(), any(), any(), any())).thenReturn(null)

        mockMvc.perform(
            get("/api/v1/app/promo-codes/best")
                .param("serviceId", serviceId.toString())
                .param("masterId", masterId.toString())
                .with(mockUser(role = Role.CLIENT, userId = userId)),
        ).andExpect(status().isOk)

        verify(promoCodeService).getBestForUser(eq(userId), eq(serviceId), eq(masterId), eq(PaymentMode.FULL_CARD))
    }

    @Test
    fun `GET mine returns user's promo codes`() {
        val codes = listOf(
            UserPromoCodeDto(
                id = UUID.randomUUID(),
                code = "WELCOME",
                type = PromoCodeType.MARKETING,
                typeLabel = "Маркетинг",
                discountLabel = "100 ₽",
                minOrderRubles = 500,
                validUntil = null,
                usedAt = null,
                availability = "AVAILABLE",
                canApplyNow = true,
            ),
        )
        whenever(promoCodeService.getUserPromoCodes(userId)).thenReturn(codes)

        mockMvc.perform(get("/api/v1/app/promo-codes/mine").with(mockUser(role = Role.CLIENT, userId = userId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].code").value("WELCOME"))
    }
}
