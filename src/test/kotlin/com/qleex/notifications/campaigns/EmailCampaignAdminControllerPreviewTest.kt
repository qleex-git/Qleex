package com.qleex.notifications.campaigns

import com.qleex.TestSecurityArgumentResolver
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(EmailCampaignAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class EmailCampaignAdminControllerPreviewTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var service: EmailCampaignService
    @MockitoBean lateinit var actorEmailResolver: CampaignActorEmailResolver
    @MockitoBean lateinit var audienceQueryService: AudienceQueryService
    @MockitoBean lateinit var campaignsProperties: EmailCampaignsProperties
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter
    @MockitoBean lateinit var clientIpResolver: com.qleex.security.ClientIpResolver

    private val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    @Test
    fun `POST preview — happy path returns size, sample, capWarning=false, cap`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        whenever(campaignsProperties.audienceCap).thenReturn(10_000)

        val campaign = EmailCampaign(
            title = "x", subject = "y", bodyHtmlSanitized = "<p>z</p>",
            audienceFilter = """{"roles":["CLIENT"]}""",
            createdByEmailSnapshot = "admin@qleex.com", createdByRoleSnapshot = "ADMIN",
        )
        whenever(service.get(eq(campaignId))).thenReturn(campaign)
        whenever(service.parseAudienceSpec(eq(campaign.audienceFilter)))
            .thenReturn(AudienceSpec(roles = listOf(Role.CLIENT)))
        whenever(audienceQueryService.count(any())).thenReturn(42L)
        whenever(audienceQueryService.sampleMaskedEmails(any(), eq(10)))
            .thenReturn(listOf("a***@test.com", "b***@test.com"))

        mockMvc.perform(post("/api/v1/admin/email-campaigns/$campaignId/preview").with(mockUser(role = Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.audienceSize").value(42))
            .andExpect(jsonPath("$.data.sampleMaskedEmails[0]").value("a***@test.com"))
            .andExpect(jsonPath("$.data.sampleMaskedEmails[1]").value("b***@test.com"))
            .andExpect(jsonPath("$.data.capWarning").value(false))
            .andExpect(jsonPath("$.data.cap").value(10_000))
    }

    @Test
    fun `POST preview — capWarning=true when size exceeds cap (still 200, NOT 422)`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        whenever(campaignsProperties.audienceCap).thenReturn(1000)

        val campaign = EmailCampaign(
            title = "x", subject = "y", bodyHtmlSanitized = "<p>z</p>",
            audienceFilter = "{}",
            createdByEmailSnapshot = "a@q.com", createdByRoleSnapshot = "ADMIN",
        )
        whenever(service.get(eq(campaignId))).thenReturn(campaign)
        whenever(service.parseAudienceSpec(eq("{}"))).thenReturn(AudienceSpec.EMPTY)
        whenever(audienceQueryService.count(any())).thenReturn(5000L)
        whenever(audienceQueryService.sampleMaskedEmails(any(), eq(10))).thenReturn(emptyList())

        mockMvc.perform(post("/api/v1/admin/email-campaigns/$campaignId/preview").with(mockUser(role = Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.audienceSize").value(5000))
            .andExpect(jsonPath("$.data.capWarning").value(true))
            .andExpect(jsonPath("$.data.cap").value(1000))
    }

    @Test
    fun `POST preview — feature flag OFF returns 404`() {
        whenever(campaignsProperties.enabled).thenReturn(false)

        mockMvc.perform(post("/api/v1/admin/email-campaigns/$campaignId/preview").with(mockUser(role = Role.ADMIN)))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `POST preview — invalid audience filter surfaces 409 from BusinessRuleException`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        whenever(campaignsProperties.audienceCap).thenReturn(10_000)

        val campaign = EmailCampaign(
            title = "x", subject = "y", bodyHtmlSanitized = "<p>z</p>",
            audienceFilter = """{"unknownField":1}""",
            createdByEmailSnapshot = "a@q.com", createdByRoleSnapshot = "ADMIN",
        )
        whenever(service.get(eq(campaignId))).thenReturn(campaign)
        whenever(service.parseAudienceSpec(any())).thenThrow(
            BusinessRuleException("bad filter", ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER),
        )

        mockMvc.perform(post("/api/v1/admin/email-campaigns/$campaignId/preview").with(mockUser(role = Role.ADMIN)))
            .andExpect(status().isConflict)
    }
}
