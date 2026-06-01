package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.auth.sender.SmsSender
import com.qleex.bot.NotificationService
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.transport.MagicLinkEmailService
import com.qleex.notifications.transport.OtpEmailService
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Full-context HTTP smoke for magic-link with the feature flag ON — the
 * "enable + smoke test" the runbook describes, executed against a real Spring
 * context + Testcontainers Postgres/Redis (the closest reproduction of a
 * deployed environment that runs from the dev machine).
 *
 * Unlike [MagicLinkAuthIntegrationTest] (service-level), this drives the actual
 * wire path: AuthController → SecurityConfig permitAll → MagicLinkFeatureFlag
 * gate → AuthService → MagicLinkService (real DB) → link build → verify (real
 * single-use consume). The email send is stubbed at [MagicLinkEmailService] so
 * the test captures the emitted login URL (the raw token is never stored — only
 * its hash — so the link is the only place to read it) without depending on the
 * full render/consent/provider chain.
 *
 * Turnstile + SypexGeo are already disabled by the `test` profile; rate-limit is
 * disabled here so repeated requests from the one MockMvc IP don't hit the otp
 * bucket (the bucket itself is covered by RateLimitFilterTest).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("integration")
class MagicLinkHttpSmokeTest {

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:18-3.6").asCompatibleSubstituteFor("postgres"),
        ).withDatabaseName("qleex_test").withUsername("qleex").withPassword("qleex")

        @JvmStatic
        val redis: GenericContainer<*> = GenericContainer("redis:7-alpine").withExposedPorts(6379)

        init {
            postgres.start()
            redis.start()
        }

        @DynamicPropertySource
        @JvmStatic
        fun props(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            registry.add("spring.data.redis.host", redis::getHost)
            registry.add("spring.data.redis.port") { redis.getMappedPort(6379) }
            // The whole point of this smoke — the feature ON.
            registry.add("app.auth.magic-link.enabled") { "true" }
            registry.add("app.rate-limit.enabled") { "false" }
        }
    }

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var identities: UserAuthIdentityRepository

    @MockitoSpyBean lateinit var magicLinkEmailService: MagicLinkEmailService

    // Mirror AbstractIntegrationTest's collaborators so the context boots identically.
    @MockitoBean lateinit var notificationService: NotificationService
    @MockitoBean lateinit var smsSender: SmsSender
    @MockitoBean lateinit var otpEmailService: OtpEmailService

    @BeforeEach
    fun stubEmailSend() {
        // Capture the link without exercising render/consent/provider — the send
        // returns a benign Sent result (AuthService ignores the value).
        doReturn(DeliveryResult.Sent("smoke")).whenever(magicLinkEmailService)
            .sendMagicLink(any(), any(), anyOrNull(), any())
        clearInvocations(magicLinkEmailService)
    }

    private fun requestLink(email: String, host: String = "qleex.com") =
        mockMvc.perform(
            post("/api/v1/auth/email/magic-link/request")
                .header("Host", host)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"$email"}"""),
        )

    private fun verifyToken(token: String) =
        mockMvc.perform(
            post("/api/v1/auth/email/magic-link/verify")
                .header("Host", "qleex.com")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"token":"$token"}"""),
        )

    /** Pull the freshly-emitted `#token=` value out of the captured login URL. */
    private fun captureIssuedToken(email: String): String {
        val captor = argumentCaptor<String>()
        verify(magicLinkEmailService).sendMagicLink(eq(email), captor.capture(), anyOrNull(), any())
        val loginUrl = captor.firstValue
        assertTrue(loginUrl.contains("/auth/magic#token="), "login URL must carry a fragment token: $loginUrl")
        return loginUrl.substringAfter("#token=")
    }

    @Test
    fun `config endpoint advertises the flag as ON`() {
        mockMvc.perform(get("/api/v1/public/config"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.featureFlags.magicLinkEnabled").value(true))
    }

    @Test
    fun `new email — request 200 then verify yields registration_pending`() {
        requestLink("smoke-new@example.com").andExpect(status().isOk)
        val token = captureIssuedToken("smoke-new@example.com")

        verifyToken(token)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.result").value("registration_pending"))
            .andExpect(jsonPath("$.data.pendingRegistration").exists())
    }

    @Test
    fun `existing CLIENT — request 200 then verify authenticates with tokens`() {
        val email = "smoke-client@example.com"
        val user = users.save(User(role = Role.CLIENT, accountContext = AccountContext.CLIENT))
        identities.save(
            UserAuthIdentity(
                user = user, provider = AuthProvider.EMAIL, providerUserId = email,
                verified = true, accountContext = AccountContext.CLIENT,
            ),
        )

        requestLink(email).andExpect(status().isOk)
        val token = captureIssuedToken(email)

        verifyToken(token)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.result").value("authenticated"))
            .andExpect(jsonPath("$.data.accessToken").exists())
            .andExpect(jsonPath("$.data.refreshToken").exists())
    }

    @Test
    fun `token is single-use — a second verify of the same token is 401`() {
        requestLink("smoke-reuse@example.com").andExpect(status().isOk)
        val token = captureIssuedToken("smoke-reuse@example.com")

        verifyToken(token).andExpect(status().isOk)
        verifyToken(token).andExpect(status().isUnauthorized)
    }

    @Test
    fun `invalid token verify is a generic 401`() {
        verifyToken("not-a-real-token").andExpect(status().isUnauthorized)
    }

    @Test
    fun `staff sub-site is 404 even with the flag ON`() {
        requestLink("smoke-staff@example.com", host = "admin.qleex.com")
            .andExpect(status().isNotFound)
    }
}
