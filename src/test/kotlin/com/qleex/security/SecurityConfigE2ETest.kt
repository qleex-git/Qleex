package com.qleex.security

import com.qleex.auth.AccessTokenBlocklistService
import com.qleex.config.TestDataController
import com.qleex.masters.MasterActivityService
import com.qleex.masters.MasterProfileService
import com.qleex.masters.MasterScheduleCommandService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.cache.CacheManager
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.web.FilterChainProxy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext

// SecurityConfig is not auto-loaded in @WebMvcTest — import it explicitly.
// Wraps SecurityFilterChain in FilterChainProxy and adds it to MockMvc so that
// Spring Security authorization rules (denyAll, IP check) are evaluated.
// JwtAuthFilter passes through (no Bearer token) and
// RateLimitFilter passes through (mock props.enabled returns false by default).
@WebMvcTest(TestDataController::class)
@ActiveProfiles("e2e")
@TestPropertySource(properties = ["app.test.enabled=true"])
@Import(SecurityConfig::class)
class SecurityConfigE2ETest {

    @Autowired lateinit var context: WebApplicationContext

    @Autowired lateinit var securityFilterChain: SecurityFilterChain

    lateinit var mockMvc: MockMvc

    // SecurityConfig deps
    @MockitoBean lateinit var corsProperties: CorsProperties

    // TestDataController deps
    @MockitoBean lateinit var jdbcTemplate: JdbcTemplate

    @MockitoBean lateinit var userRepository: UserRepository

    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var masterServiceCrudService: com.qleex.masters.MasterServiceCrudService

    @MockitoBean lateinit var masterScheduleCommandService: MasterScheduleCommandService

    @MockitoBean lateinit var masterProfileRepository: MasterProfileRepository

    @MockitoBean lateinit var masterServiceRepository: MasterServiceRepository

    @MockitoBean lateinit var cacheManager: CacheManager

    // JwtAuthFilter deps (real filter bean) — also used by TestDataController
    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var masterActivityService: MasterActivityService

    // RateLimitFilter deps (real filter bean); mock props.enabled returns false → passes through
    @MockitoBean lateinit var rateLimitProperties: RateLimitProperties

    @MockitoBean lateinit var clientIpResolver: ClientIpResolver

    @MockitoBean lateinit var accessTokenBlocklistService: AccessTokenBlocklistService

    @MockitoBean lateinit var meterRegistry: MeterRegistry

    @MockitoBean lateinit var stringRedisTemplate: org.springframework.data.redis.core.StringRedisTemplate

    @MockitoBean lateinit var auditService: com.qleex.audit.AuditService

    @MockitoBean lateinit var ipSecurityProperties: IpSecurityProperties

    @BeforeEach
    fun setUp() {
        whenever(corsProperties.allowedOrigins).thenReturn(listOf("http://localhost:3000"))
        whenever(ipSecurityProperties.staffIpAllowlist).thenReturn(emptyList())
        // Resolve delegates to remoteAddr — tests expect the IP check to see the mocked request IP.
        whenever(clientIpResolver.resolve(org.mockito.kotlin.any())).thenAnswer { inv ->
            (inv.arguments[0] as jakarta.servlet.http.HttpServletRequest).remoteAddr
        }
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .addFilter<DefaultMockMvcBuilder>(FilterChainProxy(listOf(securityFilterChain)))
            .build()
    }

    @Test
    fun `api test reset is accessible from localhost in e2e mode`() {
        // MockMvc default remoteAddr = 127.0.0.1 (loopback) → IP check passes
        mockMvc.perform(post("/api/test/reset"))
            .andExpect(status().isOk)
    }

    @Test
    fun `api test reset returns 401 for anonymous request from public IP in e2e mode`() {
        // anonymous + public IP → AuthorizationDecision(false) → authenticationEntryPoint → 401
        mockMvc.perform(
            post("/api/test/reset").with { req -> req.remoteAddr = "203.0.113.5"; req },
        )
            .andExpect(status().isUnauthorized)
    }
}
