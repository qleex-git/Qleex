package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.enums.MasterProfileType
import com.qleex.salons.SalonBookingService
import com.qleex.salons.dto.CreateSalonBookingDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.entity.SalonMasterService
import com.qleex.salons.entity.SalonService
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonServiceRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * Read-path ↔ write-path parity for salon bookings, against a real PostgreSQL.
 *
 * The salon read path (`getAvailableSlotsForSalonMaster`) enumerates slots from the
 * SALON MASTER's own schedule. Before the fix, `SalonBookingService.createSalonBooking`
 * delegated to `BookingService.createBooking` against the salon OWNER's `MasterProfile`,
 * so `assertBookable` validated the OWNER's weekly window instead. The two tests below
 * pin both directions of that divergence end-to-end, including the DB-level guards
 * (`no_master_double_booking` / `no_salon_master_double_booking`) that must survive.
 *
 * Fixture: owner works MONDAY only; the salon master works SUNDAY only. Both windows
 * are in the same timezone (Europe/Moscow, from the owner profile — which is also what
 * the read path uses).
 */
class SalonBookingScheduleIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var salonBookingService: SalonBookingService

    @Autowired lateinit var slotAvailabilityService: SlotAvailabilityService

    @Autowired lateinit var salonRepository: SalonRepository

    @Autowired lateinit var salonMasterRepository: SalonMasterRepository

    @Autowired lateinit var salonServiceRepository: SalonServiceRepository

    @Autowired lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Autowired lateinit var salonMasterScheduleRepository: SalonMasterScheduleRepository

    @Autowired lateinit var bookingRepository: BookingRepository

    private val zone: ZoneId = ZoneId.of("Europe/Moscow")

    // Two weeks out: inside the 90-day max-advance, past the 120-minute min-advance.
    private val sunday: LocalDate = LocalDate.now(zone)
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))
    private val monday: LocalDate = sunday.with(TemporalAdjusters.next(java.time.DayOfWeek.MONDAY))

    private lateinit var client: User
    private lateinit var ownerProfile: MasterProfile
    private lateinit var salon: Salon
    private lateinit var salonMaster: SalonMaster
    private lateinit var salonServiceId: UUID

    @BeforeEach
    fun setUp() {
        val ownerUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        client = userRepository.save(User(role = Role.CLIENT))

        masterProfileService.createProfile(
            ownerUser,
            UpsertMasterProfileDto(displayName = "Salon Owner", city = "Moscow", timezone = zone.id),
        )
        val ownerService = masterServiceCrudService.addService(
            ownerUser,
            CreateMasterServiceDto(title = "Стрижка", price = 3000, durationMinutes = 60),
        )
        // The OWNER's own chair is open on MONDAY only.
        masterScheduleCommandService.replaceSchedule(
            ownerUser,
            UpsertScheduleDto(
                slots = listOf(
                    ScheduleSlotDto(
                        dayOfWeek = com.qleex.masters.enums.DayOfWeek.MONDAY,
                        startTime = LocalTime.of(9, 0),
                        endTime = LocalTime.of(18, 0),
                    ),
                ),
            ),
        )
        ownerProfile = masterProfileRepository.findByUserId(ownerUser.id!!)!!.apply {
            moderationStatus = MasterModerationStatus.APPROVED
            profileType = MasterProfileType.SALON_OWNER
        }
        masterProfileRepository.saveAndFlush(ownerProfile)

        salon = salonRepository.saveAndFlush(Salon(name = "Тест-салон", owner = ownerUser, city = "Moscow"))
        salonMaster = salonMasterRepository.saveAndFlush(
            SalonMaster(salon = salon, displayName = "Салонный мастер"),
        )
        // The SALON MASTER works SUNDAY only — the day the owner is closed.
        salonMasterScheduleRepository.saveAndFlush(
            SalonMasterSchedule(
                salonMaster = salonMaster,
                dayOfWeek = com.qleex.masters.enums.DayOfWeek.SUNDAY,
                startTime = LocalTime.of(10, 0),
                endTime = LocalTime.of(16, 0),
            ),
        )

        val catalogService = salonServiceRepository.saveAndFlush(
            SalonService(salon = salon, name = "Стрижка", priceKopecks = 300_000L, durationMinutes = 60),
        )
        salonServiceId = catalogService.id!!
        salonMasterServiceRepository.saveAndFlush(
            SalonMasterService(
                salonMaster = salonMaster,
                salonService = catalogService,
                masterService = masterServiceRepository.findById(ownerService.id).orElseThrow(),
            ),
        )
    }

    private fun bookAt(date: LocalDate, hour: Int) = salonBookingService.createSalonBooking(
        client,
        CreateSalonBookingDto(
            salonId = salon.id!!,
            salonMasterId = salonMaster.id!!,
            salonServiceId = salonServiceId,
            startsAt = date.atTime(hour, 0).atZone(zone).toInstant(),
        ),
    )

    @Test
    fun `a slot the salon read path offers is actually bookable, even on a day the owner does not work`() {
        val offered = slotAvailabilityService.getAvailableSlotsForSalonMaster(
            salonMaster.id!!, sunday, salonServiceId,
        )
        val elevenOClock = sunday.atTime(11, 0).atZone(zone).toInstant()
        assertTrue(
            offered.any { it.startsAt == elevenOClock },
            "read path must offer Sunday 11:00 for the salon master; got ${offered.map { it.startsAt }}",
        )

        val booking = bookAt(sunday, 11)

        assertNotNull(booking.id)
        val persisted = bookingRepository.findById(booking.id).orElseThrow()
        assertEquals(salonMaster.id, persisted.salonMaster?.id)
        assertEquals(ownerProfile.id, persisted.master.id)
    }

    @Test
    fun `a time inside the owner's window but outside the salon master's is rejected`() {
        // Monday 12:00 is squarely inside the OWNER's 09:00-18:00 window, and the salon
        // master does not work Mondays at all — the read path offers nothing there.
        assertTrue(
            slotAvailabilityService.getAvailableSlotsForSalonMaster(
                salonMaster.id!!, monday, salonServiceId,
            ).isEmpty(),
        )

        val ex = assertThrows<BusinessRuleException> { bookAt(monday, 12) }
        assertEquals("Выбранное время вне рабочих часов мастера салона", ex.message)
        assertEquals(0, bookingRepository.count())
    }

    @Test
    fun `a time past the salon master's window end on a working day is rejected`() {
        // Sunday 16:00-17:00 runs off the end of the salon master's 10:00-16:00 window.
        val ex = assertThrows<BusinessRuleException> { bookAt(sunday, 16) }
        assertEquals("Выбранное время вне рабочих часов мастера салона", ex.message)
    }

    @Test
    fun `the anti-double-booking guard still fires for the salon master`() {
        bookAt(sunday, 11)
        val ex = assertThrows<BusinessRuleException> { bookAt(sunday, 11) }
        assertEquals("Выбранный временной слот уже занят", ex.message)
        assertEquals(1, bookingRepository.count())
    }
}
