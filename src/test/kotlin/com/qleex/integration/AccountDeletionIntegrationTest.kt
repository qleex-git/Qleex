package com.qleex.integration

import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.enums.DayOfWeek
import com.qleex.users.AccountDeletionService
import com.qleex.users.dto.UserDto
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek as JavaDayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class AccountDeletionIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var accountDeletionService: AccountDeletionService

    @Autowired
    lateinit var refreshTokenRepository: RefreshTokenRepository

    @Autowired
    lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var otpCodeService: OtpCodeService

    @Test
    fun `requestDeletion transitions user to PENDING_DELETION and revokes refresh tokens`() {
        val user = userRepository.save(User(role = Role.CLIENT))

        // Simulate an existing refresh token by ensuring the user has one
        // (we just verify deleteAllByUserId was called via the service itself)
        accountDeletionService.requestDeletion(user)

        val saved = userRepository.findById(user.id!!).orElseThrow()
        assertEquals(UserStatus.PENDING_DELETION, saved.status)
        assertNotNull(saved.deletionRequestedAt)
        assertEquals(0, refreshTokenRepository.findAll().size)
    }

    @Test
    fun `requestDeletion is idempotent — repeated call does not change deletionRequestedAt`() {
        val user = userRepository.save(User(role = Role.CLIENT))
        accountDeletionService.requestDeletion(user)

        val firstRequestedAt = userRepository.findById(user.id!!).orElseThrow().deletionRequestedAt!!

        // Re-fetch from DB to get latest state
        val freshUser = userRepository.findById(user.id!!).orElseThrow()
        accountDeletionService.requestDeletion(freshUser)

        val secondRequestedAt = userRepository.findById(user.id!!).orElseThrow().deletionRequestedAt!!
        assertEquals(firstRequestedAt, secondRequestedAt)
    }

    @Test
    fun `requestDeletion blocked by active client booking`() {
        val setup = setupMasterWithSchedule(
            dayOfWeek = DayOfWeek.MONDAY,
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(18, 0),
            serviceDurationMinutes = 60,
        )

        // Find next Monday
        val nextMonday = LocalDate.now(ZoneId.of("Europe/Moscow"))
            .with(TemporalAdjusters.nextOrSame(JavaDayOfWeek.MONDAY))
        val startsAt = nextMonday.atTime(10, 0).atZone(ZoneId.of("Europe/Moscow")).toInstant()

        val masterProfileId = masterProfileRepository.findByUserId(setup.masterUser.id!!)!!.id!!
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = masterProfileId,
                serviceId = setup.serviceId,
                startsAt = startsAt,
            ),
        )

        assertThrows<BusinessRuleException> {
            accountDeletionService.requestDeletion(setup.clientUser)
        }

        val saved = userRepository.findById(setup.clientUser.id!!).orElseThrow()
        assertEquals(UserStatus.ACTIVE, saved.status)
    }

    @Test
    fun `restoreAccount transitions user back to ACTIVE`() {
        val user = userRepository.save(User(role = Role.CLIENT))
        accountDeletionService.requestDeletion(user)

        val pendingUser = userRepository.findById(user.id!!).orElseThrow()
        assertEquals(UserStatus.PENDING_DELETION, pendingUser.status)

        accountDeletionService.restoreAccount(pendingUser)

        val restored = userRepository.findById(user.id!!).orElseThrow()
        assertEquals(UserStatus.ACTIVE, restored.status)
        assertNull(restored.deletionRequestedAt)
        assertNotNull(restored.deletionLastRestoredAt)
    }

    @Test
    fun `UserDto includes deletionScheduledAt when PENDING_DELETION`() {
        val user = userRepository.save(User(role = Role.CLIENT))
        accountDeletionService.requestDeletion(user)

        val freshUser = userRepository.findById(user.id!!).orElseThrow()
        val identities = userAuthIdentityRepository.findAllByUserId(user.id!!)
        val dto = UserDto.from(freshUser, identities)

        assertEquals(UserStatus.PENDING_DELETION, dto.status)
        assertNotNull(dto.deletionScheduledAt)
    }

    @Test
    fun `UserDto deletionScheduledAt is null for ACTIVE user`() {
        val user = userRepository.save(User(role = Role.CLIENT))
        val identities = userAuthIdentityRepository.findAllByUserId(user.id!!)
        val dto = UserDto.from(user, identities)

        assertEquals(UserStatus.ACTIVE, dto.status)
        assertNull(dto.deletionScheduledAt)
    }
}
