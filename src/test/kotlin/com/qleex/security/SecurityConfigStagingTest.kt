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

// Mirrors SecurityConfigE2ETest but with profile=staging — verifies that staging acts
// as a second "test endpoints allowed (IP-gated)" profile beyond e2e. Prevents
// accidental regression if someone tightens the profile check back to e2e-only.
@WebMvcTest(TestDataController::class)
@ActiveProfiles("staging")
@TestPropertySource(properties = ["app.test.enabled=true"])
@Import(SecurityConfig::class)
class SecurityConfigStagingTest {

    @Autowired lateinit var context: WebApplicationContext

    @Autowired lateinit var securityFilterChain: SecurityFilterChain

    lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var corsProperties: CorsProperties

    @MockitoBean lateinit var jdbcTemplate: JdbcTemplate

    @MockitoBean lateinit var userRepository: UserRepository

    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var masterServiceCrudService: com.qleex.masters.MasterServiceCrudService

    @MockitoBean lateinit var masterScheduleCommandService: MasterScheduleCommandService

    @MockitoBean lateinit var masterProfileRepository: MasterProfileRepository

    @MockitoBean lateinit var masterServiceRepository: MasterServiceRepository

    @MockitoBean lateinit var cacheManager: CacheManager

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var masterActivityService: MasterActivityService

    @MockitoBean lateinit var rateLimitProperties: RateLimitProperties

    @MockitoBean lateinit var clientIpResolver: ClientIpResolver

    @MockitoBean lateinit var accessTokenBlocklistService: AccessTokenBlocklistService

    @MockitoBean lateinit var meterRegistry: MeterRegistry

    @MockitoBean lateinit var stringRedisTemplate: org.springframework.data.redis.core.StringRedisTemplate

    @MockitoBean lateinit var auditService: com.qleex.audit.AuditService

    @MockitoBean lateinit var ipSecurityProperties: IpSecurityProperties

    @BeforeEach
    fun setUp() {
        whenever(corsProperties.allowedOrigins).thenReturn(listOf("https://staging.qleex.com"))
        whenever(ipSecurityProperties.staffIpAllowlist).thenReturn(emptyList())
        whenever(clientIpResolver.resolve(org.mockito.kotlin.any())).thenAnswer { inv ->
            (inv.arguments[0] as jakarta.servlet.http.HttpServletRequest).remoteAddr
        }
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .addFilter<DefaultMockMvcBuilder>(FilterChainProxy(listOf(securityFilterChain)))
            .build()
    }

    @Test
    fun `api test reset is accessible from loopback in staging profile with test enabled`() {
        mockMvc.perform(post("/api/test/reset"))
            .andExpect(status().isOk)
    }

    @Test
    fun `api test reset returns 401 from public ip in staging profile`() {
        mockMvc.perform(
            post("/api/test/reset").with { req -> req.remoteAddr = "203.0.113.5"; req },
        )
            .andExpect(status().isUnauthorized)
    }
}

// Second class for staging + app.test.enabled=false — guards against accidental QA
// window left open. Property is class-scoped on @TestPropertySource so this needs
// a separate class.
@WebMvcTest(TestDataController::class)
@ActiveProfiles("staging")
@TestPropertySource(properties = ["app.test.enabled=false"])
@Import(SecurityConfig::class)
class SecurityConfigStagingTestDisabledTest {

    @Autowired lateinit var context: WebApplicationContext

    @Autowired lateinit var securityFilterChain: SecurityFilterChain

    lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var corsProperties: CorsProperties

    @MockitoBean lateinit var jdbcTemplate: JdbcTemplate

    @MockitoBean lateinit var userRepository: UserRepository

    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var masterServiceCrudService: com.qleex.masters.MasterServiceCrudService

    @MockitoBean lateinit var masterScheduleCommandService: MasterScheduleCommandService

    @MockitoBean lateinit var masterProfileRepository: MasterProfileRepository

    @MockitoBean lateinit var masterServiceRepository: MasterServiceRepository

    @MockitoBean lateinit var cacheManager: CacheManager

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var masterActivityService: MasterActivityService

    @MockitoBean lateinit var rateLimitProperties: RateLimitProperties

    @MockitoBean lateinit var clientIpResolver: ClientIpResolver

    @MockitoBean lateinit var accessTokenBlocklistService: AccessTokenBlocklistService

    @MockitoBean lateinit var meterRegistry: MeterRegistry

    @MockitoBean lateinit var stringRedisTemplate: org.springframework.data.redis.core.StringRedisTemplate

    @MockitoBean lateinit var auditService: com.qleex.audit.AuditService

    @MockitoBean lateinit var ipSecurityProperties: IpSecurityProperties

    @BeforeEach
    fun setUp() {
        whenever(corsProperties.allowedOrigins).thenReturn(listOf("https://staging.qleex.com"))
        whenever(ipSecurityProperties.staffIpAllowlist).thenReturn(emptyList())
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .addFilter<DefaultMockMvcBuilder>(FilterChainProxy(listOf(securityFilterChain)))
            .build()
    }

    @Test
    fun `api test reset is denied even from loopback when test flag disabled`() {
        // staging profile but app.test.enabled=false → denyAll branch → 401 for anonymous.
        mockMvc.perform(post("/api/test/reset"))
            .andExpect(status().isUnauthorized)
    }
}
