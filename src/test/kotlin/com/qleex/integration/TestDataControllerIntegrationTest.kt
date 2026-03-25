package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bot.NotificationService
import com.qleex.common.exception.NotFoundException
import com.qleex.config.TestDataController
import com.qleex.security.JwtService
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import javax.sql.DataSource

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("e2e", "test")
@Tag("integration")
class TestDataControllerIntegrationTest {

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:18-3.5").asCompatibleSubstituteFor("postgres"),
        )
            .withDatabaseName("qleex_test")
            .withUsername("qleex")
            .withPassword("qleex")

        @JvmStatic
        val redis: GenericContainer<*> = GenericContainer("redis:7-alpine")
            .withExposedPorts(6379)

        init {
            postgres.start()
            redis.start()
        }

        @DynamicPropertySource
        @JvmStatic
        fun overrideProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            registry.add("spring.data.redis.host", redis::getHost)
            registry.add("spring.data.redis.port") { redis.getMappedPort(6379) }
        }
    }

    @MockitoBean
    lateinit var notificationService: NotificationService

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var testDataController: TestDataController

    @Autowired
    lateinit var jwtService: JwtService

    @Autowired
    lateinit var userRepository: UserRepository

    @Autowired
    lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @AfterEach
    fun cleanDatabase() {
        dataSource.connection.use { conn ->
            conn.createStatement().execute(
                """
                TRUNCATE outbox_events, payments, master_payout_settings,
                client_tag_assignments, master_tags, client_notes,
                bookings,
                master_portfolio_photos, master_schedules, master_services, master_profiles,
                subscriptions, salons, reviews,
                refresh_tokens, user_auth_identities, otp_codes,
                telegram_login_sessions, telegram_link_tokens,
                audit_events, analytics_events, users CASCADE
                """.trimIndent()
            )
        }
    }

    @Test
    fun `getToken - phone found - returns valid access token`() {
        val user = userRepository.save(User(role = Role.CLIENT, name = "Test", accountContext = AccountContext.CLIENT))
        userAuthIdentityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.PHONE,
                providerUserId = "+79990000099",
                verified = true,
                accountContext = AccountContext.CLIENT,
            )
        )

        val response = testDataController.getToken(TestDataController.TokenRequest(phone = "+79990000099"))

        assertEquals(HttpStatus.OK, response.statusCode)
        val accessToken = response.body!!.data!!.accessToken
        assertTrue(accessToken.isNotBlank(), "accessToken must not be blank")
        assertTrue(jwtService.isTokenValid(accessToken), "accessToken must be a valid JWT")
        assertEquals(user.id, jwtService.extractUserId(accessToken))
    }

    @Test
    fun `getToken - phone not found - throws NotFoundException`() {
        assertThrows<NotFoundException> {
            testDataController.getToken(TestDataController.TokenRequest(phone = "+79999999999"))
        }
    }
}
