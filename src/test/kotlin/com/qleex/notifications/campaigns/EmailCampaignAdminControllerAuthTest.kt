package com.qleex.notifications.campaigns

import com.qleex.TestSecurityArgumentResolver
import com.qleex.WithMockQleeUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

/**
 * PR-§11.5 — pin the @PreAuthorize contract on every campaign endpoint.
 *
 * `MANAGE_EMAIL_CAMPAIGNS` is granted to ADMIN + SUPER_ADMIN only
 * (RolePermissions.kt). SUPPORT does NOT receive this permission — the
 * 10k-recipient blast radius is too broad for first-line support
 * agents. CLIENT / MASTER / FINANCE are obviously excluded.
 *
 * Each role × representative endpoint = a positive (200/non-403) for
 * ADMIN/SUPER_ADMIN, a 403 for everyone else. The class-level
 * `@PreAuthorize("hasAuthority('PERM_MANAGE_EMAIL_CAMPAIGNS')")` is
 * the gate; this test pins that gate is firing.
 *
 * Why `/schedule` is the representative endpoint: it has the broadest
 * blast radius (10k bulk INSERT + provider calls); if the gate is
 * broken anywhere, it would let SUPPORT shoot themselves in the foot
 * here first. The class-level annotation covers ALL endpoints in
 * lock-step, so one endpoint × all roles is sufficient to pin the
 * contract.
 */
@WebMvcTest(EmailCampaignAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class EmailCampaignAdminControllerAuthTest {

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

    private val campaignId = UUID.fromString("11111111-2222-3333-4444-555555555555")

    private fun scheduleRequest() = post("/api/v1/admin/email-campaigns/$campaignId/schedule")
        .contentType(MediaType.APPLICATION_JSON)
        .content("""{"scheduledAt":"2099-01-01T00:00:00Z","reason":"x"}""")

    @Test
    @WithMockQleeUser(role = Role.SUPPORT)
    fun `SUPPORT role gets 403 on schedule (no MANAGE_EMAIL_CAMPAIGNS grant)`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        mockMvc.perform(scheduleRequest()).andExpect(status().isForbidden)
    }

    @Test
    @WithMockQleeUser(role = Role.CLIENT)
    fun `CLIENT role gets 403 on schedule`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        mockMvc.perform(scheduleRequest()).andExpect(status().isForbidden)
    }

    @Test
    @WithMockQleeUser(role = Role.MASTER)
    fun `MASTER role gets 403 on schedule`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        mockMvc.perform(scheduleRequest()).andExpect(status().isForbidden)
    }

    @Test
    @WithMockQleeUser(role = Role.FINANCE)
    fun `FINANCE role gets 403 on schedule (no marketing surface)`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        mockMvc.perform(scheduleRequest()).andExpect(status().isForbidden)
    }

    @Test
    @WithMockQleeUser(role = Role.ADMIN)
    fun `ADMIN role is past the gate (status not 403)`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        val response = mockMvc.perform(scheduleRequest()).andReturn().response
        assert(response.status != 403) {
            "ADMIN must NOT be forbidden by class-level @PreAuthorize; got status=${response.status}"
        }
    }

    @Test
    @WithMockQleeUser(role = Role.SUPER_ADMIN)
    fun `SUPER_ADMIN role is past the gate (status not 403)`() {
        whenever(campaignsProperties.enabled).thenReturn(true)
        val response = mockMvc.perform(scheduleRequest()).andReturn().response
        assert(response.status != 403) {
            "SUPER_ADMIN must NOT be forbidden by class-level @PreAuthorize; got status=${response.status}"
        }
    }
}
