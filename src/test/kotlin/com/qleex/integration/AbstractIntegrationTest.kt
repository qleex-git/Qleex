package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.auth.sender.SmsSender
import com.qleex.bot.NotificationService
import com.qleex.masters.MasterProfileService
import com.qleex.masters.MasterScheduleCommandService
import com.qleex.masters.MasterServiceCrudService
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.notifications.transport.OtpEmailService
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.LocalTime
import java.util.UUID
import javax.sql.DataSource

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Tag("integration")
abstract class AbstractIntegrationTest {

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:18-3.6").asCompatibleSubstituteFor("postgres"),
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

    @MockitoBean
    lateinit var smsSender: SmsSender

    @MockitoBean
    lateinit var otpEmailService: OtpEmailService

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var userRepository: UserRepository

    @Autowired
    lateinit var masterProfileService: MasterProfileService

    @Autowired
    lateinit var masterServiceCrudService: MasterServiceCrudService

    @Autowired
    lateinit var masterScheduleCommandService: MasterScheduleCommandService

    @Autowired
    lateinit var masterServiceRepository: MasterServiceRepository

    @Autowired
    lateinit var masterProfileRepository: MasterProfileRepository

    @AfterEach
    fun cleanDatabase() {
        dataSource.connection.use { conn ->
            conn.createStatement().execute(
                """
                TRUNCATE outbox_events, payments, master_payout_settings,
                client_tag_assignments, master_tags, client_notes,
                bookings,
                master_portfolio_photos, master_schedules, master_services, master_profiles,
                salons, reviews,
                refresh_tokens, user_auth_identities, otp_codes,
                telegram_login_sessions, telegram_link_tokens,
                user_saved_addresses,
                audit_events, analytics_events, users CASCADE
                """.trimIndent()
            )
        }
    }

    data class MasterSetup(
        val masterUser: User,
        val clientUser: User,
        val masterId: UUID,
        val serviceId: UUID,
    )

    protected fun setupMasterWithSchedule(
        timezone: String = "Europe/Moscow",
        dayOfWeek: DayOfWeek = DayOfWeek.MONDAY,
        startTime: LocalTime = LocalTime.of(9, 0),
        endTime: LocalTime = LocalTime.of(18, 0),
        serviceDurationMinutes: Int = 60,
    ): MasterSetup {
        val masterUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val clientUser = userRepository.save(User(role = Role.CLIENT))

        masterProfileService.createProfile(
            masterUser,
            UpsertMasterProfileDto(
                displayName = "Test Master",
                city = "Moscow",
                timezone = timezone,
            ),
        )

        val serviceDto = masterServiceCrudService.addService(
            masterUser,
            CreateMasterServiceDto(title = "Haircut", price = 1000, durationMinutes = serviceDurationMinutes),
        )

        masterScheduleCommandService.replaceSchedule(
            masterUser,
            UpsertScheduleDto(
                slots = listOf(ScheduleSlotDto(dayOfWeek = dayOfWeek, startTime = startTime, endTime = endTime)),
            ),
        )

        // Moderation is ON by default in the integration profile, so createProfile lands the
        // master in DRAFT (off the queue, not public). A bookable master in prod is APPROVED —
        // and every public read path (catalog/detail/slots/next-slot/availability) now gates on
        // MasterVisibilityPolicy (APPROVED + ACTIVE account). Approve the master here so slot /
        // booking integration tests exercise a realistically-visible master rather than a
        // draft that (correctly) 404s on every public surface.
        val masterProfile = masterProfileRepository.findByUserId(masterUser.id!!)!!.apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.APPROVED
        }
        masterProfileRepository.save(masterProfile)

        return MasterSetup(
            masterUser = masterUser,
            clientUser = clientUser,
            masterId = masterProfile.id!!,
            serviceId = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterProfile.id!!).first().id!!,
        )
    }
}
