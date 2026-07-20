package com.qleex.security

import com.qleex.auth.AccessTokenBlocklistService
import com.qleex.common.exception.GlobalExceptionHandler
import com.qleex.masters.MasterActivityService
import com.qleex.users.AccountDeletionService
import com.qleex.users.WhoamiController
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.web.FilterChainProxy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import java.util.Optional
import java.util.UUID

// SecurityConfig is not auto-loaded in @WebMvcTest — import it explicitly.
// Wraps SecurityFilterChain in FilterChainProxy and adds it to MockMvc so that
// Spring Security authorization rules (denyAll, IP check) are evaluated.
// JwtAuthFilter passes through (no Bearer token) and
// RateLimitFilter passes through (mock props.enabled returns false by default).
@WebMvcTest(WhoamiController::class)
@Import(SecurityConfig::class, GlobalExceptionHandler::class)
class SecurityConfigNonE2ETest {

    @Autowired lateinit var context: WebApplicationContext

    @Autowired lateinit var securityFilterChain: SecurityFilterChain

    lateinit var mockMvc: MockMvc

    // SecurityConfig deps
    @MockitoBean lateinit var corsProperties: CorsProperties

    // JwtAuthFilter deps (real filter bean)
    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var userRepository: UserRepository

    @MockitoBean lateinit var masterActivityService: MasterActivityService

    // RateLimitFilter deps (real filter bean); mock props.enabled returns false → passes through
    @MockitoBean lateinit var rateLimitProperties: RateLimitProperties

    @MockitoBean lateinit var clientIpResolver: ClientIpResolver

    @MockitoBean lateinit var accessTokenBlocklistService: AccessTokenBlocklistService

    @MockitoBean lateinit var meterRegistry: MeterRegistry

    @MockitoBean lateinit var stringRedisTemplate: org.springframework.data.redis.core.StringRedisTemplate

    @MockitoBean lateinit var auditService: com.qleex.audit.AuditService

    @MockitoBean lateinit var ipSecurityProperties: IpSecurityProperties

    // WhoamiController deps
    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @MockitoBean lateinit var accountDeletionService: AccountDeletionService

    @MockitoBean lateinit var clientSelfStatsQueries: com.qleex.analytics.query.ClientSelfStatsQueries

    @MockitoBean lateinit var uiStateService: com.qleex.users.UiStateService

    // WhoamiController gained a LegalGateService dep (audit M1 — clock-aware
    // 18+ check on profile birthDate update). These tests only exercise the
    // security filter chain, so a mock is sufficient.
    @MockitoBean lateinit var legalGateService: com.qleex.legal.LegalGateService

    @BeforeEach
    fun setUp() {
        whenever(corsProperties.allowedOrigins).thenReturn(listOf("http://localhost:3000"))
        whenever(ipSecurityProperties.staffIpAllowlist).thenReturn(emptyList())
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .addFilter<DefaultMockMvcBuilder>(FilterChainProxy(listOf(securityFilterChain)))
            .build()
    }

    @Test
    fun `api test reset returns 401 for anonymous request outside e2e profile`() {
        // anonymous → denyAll() → ExceptionTranslationFilter → authenticationEntryPoint → 401
        mockMvc.perform(post("/api/test/reset"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `well-known security txt is accessible without auth`() {
        // /.well-known/** is permitAll per RFC 9116; this guards against regressions
        // if someone reorders security matchers later. We only care that the filter
        // chain doesn't reject (not 401/403) — the static resource handler may or may
        // not be wired under @WebMvcTest slice, but security runs before routing.
        val result = mockMvc.perform(get("/.well-known/security.txt")).andReturn()
        val httpStatus = result.response.status
        assertTrue(
            httpStatus != 401 && httpStatus != 403,
            "Expected /.well-known/security.txt to be permitted; got HTTP $httpStatus",
        )
    }

    @Test
    fun `public config endpoint is reachable without auth`() {
        // /api/v1/public/** is permitAll; GET /api/v1/public/config must pass the
        // real security filter chain unauthenticated. The controller isn't in this
        // @WebMvcTest slice, so routing yields 404 — but 404 (not 401/403) proves
        // security PERMITTED the request. Same assertion style as the .well-known test.
        val result = mockMvc.perform(get("/api/v1/public/config")).andReturn()
        val httpStatus = result.response.status
        assertTrue(
            httpStatus != 401 && httpStatus != 403,
            "Expected /api/v1/public/config to be permitted without auth; got HTTP $httpStatus",
        )
    }

    @Test
    fun `actuator prometheus is scrapeable without auth — otherwise every alert rule is dead`() {
        // Prometheus scrapes machine-to-machine and cannot hold a 15-minute JWT. While
        // this sat behind PERM_VIEW_ACTUATOR the scrape got 401, up{job="qleex-backend"}
        // stayed 0, and every rule in deploy/monitoring/prometheus/rules/ silently never
        // fired. Privacy comes from nginx (allow 127.0.0.1; deny all) + the container
        // publishing 8080 on loopback only — see the comment in SecurityConfig.
        val httpStatus = mockMvc.perform(get("/actuator/prometheus")).andReturn().response.status
        assertTrue(
            httpStatus != 401 && httpStatus != 403,
            "Expected /actuator/prometheus to be scrapeable without auth; got HTTP $httpStatus",
        )
    }

    @Test
    fun `other actuator endpoints still require the permission`() {
        // The permit above is scoped to the scrape path ONLY. /actuator/metrics,
        // /actuator/schedulers and friends stay behind PERM_VIEW_ACTUATOR.
        mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/actuator/schedulers")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `api test reset returns 403 for authenticated user outside e2e profile`() {
        // Simulate authenticated user via valid JWT; denyAll() → accessDeniedHandler → 403
        val userId = UUID.randomUUID()
        val user = User(role = Role.CLIENT)
        whenever(jwtService.isTokenValid("token")).thenReturn(true)
        whenever(jwtService.extractUserId("token")).thenReturn(userId)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(jwtService.extractRole("token")).thenReturn("CLIENT")

        mockMvc.perform(
            post("/api/test/reset")
                .header("Authorization", "Bearer token"),
        )
            .andExpect(status().isForbidden)
    }
}
