package com.qleex.config

import com.qleex.auth.AccountContext
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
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
import com.qleex.security.JwtService
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.cache.CacheManager
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalTime
import java.util.UUID

@RestController
// Staging QA reuses /api/test/reset + /api/test/seed endpoints to reset state
// between runs. SecurityConfig keeps the IP + profile + flag guards in place, so
// this is not a prod-exposure risk — prod never matches either profile.
@Profile("e2e | staging")
@ConditionalOnProperty("app.test.enabled", havingValue = "true")
@RequestMapping("/api/test")
class TestDataController(
    private val jdbcTemplate: JdbcTemplate,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val masterProfileService: MasterProfileService,
    private val masterServiceCrudService: MasterServiceCrudService,
    private val masterScheduleCommandService: MasterScheduleCommandService,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val environment: Environment,
    private val cacheManager: CacheManager,
    private val jwtService: JwtService,
) {
    private val log = LoggerFactory.getLogger(TestDataController::class.java)

    @PostConstruct
    fun init() {
        val profiles = environment.activeProfiles.toSet()
        require("e2e" in profiles || "staging" in profiles) {
            "TestDataController is only allowed in e2e or staging profiles, but active profiles are: $profiles"
        }
        log.warn("[TEST] TestDataController active — /api/test/reset and /api/test/seed endpoints enabled (profiles=$profiles)")
    }

    @PostMapping("/reset")
    fun reset(): ResponseEntity<ApiResponse<Nothing?>> {
        log.warn("[E2E] Resetting database and caches")
        jdbcTemplate.execute(
            """
            TRUNCATE intake_responses, intake_forms, review_photos,
            outbox_events, webhook_events,
            payment_reconfirmation_intents, card_binding_intents, saved_payment_methods, trusted_devices,
            payouts, refunds, payments, master_payout_settings,
            notification_deliveries, user_notification_preferences,
            inbox_notifications, ticket_replies, support_tickets,
            client_tag_assignments, master_tags, client_notes,
            visit_photos, master_time_blocks, favorites,
            client_packages, service_packages,
            booking_intents, gift_card_usages, gift_cards, bookings,
            service_variants, master_portfolio_photos, master_schedules, master_services, master_profiles,
            subscriptions, salons, reviews,
            refresh_tokens, user_auth_identities, otp_codes,
            telegram_login_sessions, telegram_link_tokens,
            consent_audit_log, consent_preferences,
            audit_events, analytics_events, daily_stats, hourly_booking_stats,
            users CASCADE
            """.trimIndent()
        )
        jdbcTemplate.execute("ALTER SEQUENCE booking_number_seq RESTART WITH 1")
        cacheManager.cacheNames.forEach { cacheManager.getCache(it)?.clear() }
        return ResponseEntity.ok(ApiResponse(success = true, data = null, message = "Database reset"))
    }

    data class SeedResponse(
        val masterId: UUID,
        val masterUserId: UUID,
        val serviceIds: List<UUID>,
        val clientPhone: String,
        val masterPhone: String,
    )

    @PostMapping("/seed")
    fun seed(): ResponseEntity<ApiResponse<SeedResponse>> {
        log.warn("[E2E] Seeding test data")

        val masterUser = userRepository.save(User(role = Role.MASTER, name = "Test Master", accountContext = AccountContext.MASTER))
        userAuthIdentityRepository.save(UserAuthIdentity(user = masterUser, provider = AuthProvider.PHONE, providerUserId = "+79990000001", verified = true, accountContext = AccountContext.MASTER))

        val clientUser = userRepository.save(User(role = Role.CLIENT, name = "Test Client"))
        userAuthIdentityRepository.save(UserAuthIdentity(user = clientUser, provider = AuthProvider.PHONE, providerUserId = "+79990000002", verified = true))

        masterProfileService.createProfile(
            masterUser,
            UpsertMasterProfileDto(
                displayName = "Test Master",
                city = "Екатеринбург",
                timezone = "Europe/Moscow",
                bio = "E2E test master profile",
            ),
        )

        val service1 = masterServiceCrudService.addService(
            masterUser,
            CreateMasterServiceDto(title = "Haircut", price = 1500, durationMinutes = 60),
        )
        val service2 = masterServiceCrudService.addService(
            masterUser,
            CreateMasterServiceDto(title = "Coloring", price = 3000, durationMinutes = 120),
        )

        masterScheduleCommandService.replaceSchedule(
            masterUser,
            UpsertScheduleDto(
                slots = listOf(
                    ScheduleSlotDto(dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)),
                    ScheduleSlotDto(dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)),
                    ScheduleSlotDto(dayOfWeek = DayOfWeek.WEDNESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)),
                    ScheduleSlotDto(dayOfWeek = DayOfWeek.THURSDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)),
                    ScheduleSlotDto(dayOfWeek = DayOfWeek.FRIDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)),
                ),
            ),
        )

        val masterProfile = masterProfileRepository.findByUserId(masterUser.id!!)!!
        val serviceIds = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterProfile.id!!)
            .map { it.id!! }

        val response = SeedResponse(
            masterId = masterProfile.id!!,
            masterUserId = masterUser.id!!,
            serviceIds = serviceIds,
            clientPhone = "+79990000002",
            masterPhone = "+79990000001",
        )

        return ResponseEntity.ok(ApiResponse(success = true, data = response, message = "Test data seeded"))
    }

    data class TokenRequest(val phone: String)
    data class TokenResponse(val accessToken: String)

    @PostMapping("/tokens")
    fun getToken(@RequestBody request: TokenRequest): ResponseEntity<ApiResponse<TokenResponse>> {
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.PHONE, request.phone)
            ?: throw NotFoundException("Phone not found: ${request.phone}")
        val accessToken = jwtService.generateAccessToken(identity.user)
        return ResponseEntity.ok(ApiResponse(success = true, data = TokenResponse(accessToken = accessToken)))
    }
}
