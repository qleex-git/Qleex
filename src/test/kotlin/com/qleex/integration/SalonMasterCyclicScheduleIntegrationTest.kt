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
import com.qleex.masters.enums.ScheduleType
import com.qleex.salons.SalonBookingService
import com.qleex.salons.dto.CreateSalonBookingDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterService
import com.qleex.salons.entity.SalonService
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonServiceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * V91 — a salon master on a CYCLIC rotation ("2 on / 2 off") is offered and booked
 * strictly on their cycle, against a real PostgreSQL. Proves read/write parity for the
 * salon cyclic path: both the slot listing AND `assertBookable` flow through the single
 * `SlotAvailabilityService.buildSalonMasterDayContext` entry point, so setting
 * `cyclicSchedule` there must cover both surfaces.
 *
 * Fixture: NO weekly [com.qleex.salons.entity.SalonMasterSchedule] rows — cyclic replaces
 * the weekly grid entirely. Cycle length 4 (2 work + 2 off), anchored on `anchorSunday`,
 * hours 10:00-16:00. So `anchorSunday` (offset 0) is a WORK day and `anchorSunday+2`
 * (offset 2) is an OFF day.
 */
class SalonMasterCyclicScheduleIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var salonBookingService: SalonBookingService

    @Autowired lateinit var slotAvailabilityService: SlotAvailabilityService

    @Autowired lateinit var salonRepository: SalonRepository

    @Autowired lateinit var salonMasterRepository: SalonMasterRepository

    @Autowired lateinit var salonServiceRepository: SalonServiceRepository

    @Autowired lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Autowired lateinit var bookingRepository: BookingRepository

    private val zone: ZoneId = ZoneId.of("Europe/Moscow")

    // Two weeks out: inside the 90-day max-advance, past the 120-minute min-advance.
    private val anchorSunday: LocalDate = LocalDate.now(zone)
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))
    private val workDay: LocalDate = anchorSunday // cycle offset 0 → work
    private val offDay: LocalDate = anchorSunday.plusDays(2) // cycle offset 2 → off

    private lateinit var client: User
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
        // Owner works some weekday — irrelevant to the salon master's own cyclic calendar,
        // but a profile needs a schedule to be valid.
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
        masterProfileRepository.findByUserId(ownerUser.id!!)!!.apply {
            moderationStatus = MasterModerationStatus.APPROVED
            profileType = MasterProfileType.SALON_OWNER
            masterProfileRepository.saveAndFlush(this)
        }

        salon = salonRepository.saveAndFlush(Salon(name = "Тест-салон", owner = ownerUser, city = "Moscow"))
        // A "2 on / 2 off" salon master — NO weekly schedule rows, cyclic replaces them.
        salonMaster = salonMasterRepository.saveAndFlush(
            SalonMaster(salon = salon, displayName = "Сменный мастер").apply {
                scheduleType = ScheduleType.CYCLIC
                cycleWorkDays = 2
                cycleOffDays = 2
                cycleAnchorDate = anchorSunday
                cycleStartTime = LocalTime.of(10, 0)
                cycleEndTime = LocalTime.of(16, 0)
            },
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
    fun `read path offers cyclic work-day slots and a work-day booking succeeds`() {
        val offered = slotAvailabilityService.getAvailableSlotsForSalonMaster(
            salonMaster.id!!, workDay, salonServiceId,
        )
        val elevenOClock = workDay.atTime(11, 0).atZone(zone).toInstant()
        assertTrue(
            offered.any { it.startsAt == elevenOClock },
            "cyclic read path must offer 11:00 on the work day; got ${offered.map { it.startsAt }}",
        )

        val booking = bookAt(workDay, 11)
        assertNotNull(booking.id)
        assertEquals(salonMaster.id, bookingRepository.findById(booking.id).orElseThrow().salonMaster?.id)
    }

    @Test
    fun `read path offers nothing on a cyclic off-day and a booking there is rejected`() {
        assertTrue(
            slotAvailabilityService.getAvailableSlotsForSalonMaster(
                salonMaster.id!!, offDay, salonServiceId,
            ).isEmpty(),
            "cyclic off-day must expose no slots",
        )

        val ex = assertThrows<BusinessRuleException> { bookAt(offDay, 11) }
        assertEquals("Выбранное время вне рабочих часов мастера салона", ex.message)
        assertEquals(0, bookingRepository.count())
    }
}
