package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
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
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * V86 — separate calendars: the owner's own chair and each `SalonMaster`'s chair are
 * independent, against a real PostgreSQL (both the service layer AND the DB constraints).
 *
 * `bookings.master_id` used to mean two things at once — "the salon as a business" and
 * "the owner's personal calendar". A salon booking carries `master_id = owner` AND
 * `salon_master_id = employee`, so the old `no_master_double_booking` EXCLUDE (keyed on
 * `master_id`, no `salon_master_id` predicate) plus the owner-level read-time overlap
 * check produced two symptoms of one defect:
 *
 *  1. two DIFFERENT employees of one owner could never hold overlapping bookings;
 *  2. the owner's OWN slots vanished the moment any employee was busy.
 *
 * Both while the read path honestly offered those times — offered-then-refused.
 *
 * Fixture: owner works SUNDAY (his own chair), and two employees — Аня and Оля — both work
 * SUNDAY too. Everything in Europe/Moscow.
 */
class SeparateSalonCalendarsIntegrationTest : AbstractIntegrationTest() {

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

    private lateinit var client: User
    private lateinit var ownerProfile: MasterProfile
    private lateinit var ownerService: MasterService
    private lateinit var salon: Salon
    private lateinit var anya: SalonMaster
    private lateinit var olya: SalonMaster
    private lateinit var salonServiceId: UUID

    @BeforeEach
    fun setUp() {
        val ownerUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        client = userRepository.save(User(role = Role.CLIENT))

        masterProfileService.createProfile(
            ownerUser,
            UpsertMasterProfileDto(displayName = "Владелец салона", city = "Moscow", timezone = zone.id),
        )
        val created = masterServiceCrudService.addService(
            ownerUser,
            CreateMasterServiceDto(title = "Стрижка", price = 3000, durationMinutes = 60),
        )
        // The OWNER also takes clients himself, on SUNDAY — the same day his employees work.
        masterScheduleCommandService.replaceSchedule(
            ownerUser,
            UpsertScheduleDto(
                slots = listOf(
                    ScheduleSlotDto(
                        dayOfWeek = com.qleex.masters.enums.DayOfWeek.SUNDAY,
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
        ownerService = masterServiceRepository.findById(created.id).orElseThrow()

        salon = salonRepository.saveAndFlush(Salon(name = "Тест-салон", owner = ownerUser, city = "Moscow"))
        val catalogService = salonServiceRepository.saveAndFlush(
            SalonService(salon = salon, name = "Стрижка", priceKopecks = 300_000L, durationMinutes = 60),
        )
        salonServiceId = catalogService.id!!

        anya = createEmployee("Аня", catalogService)
        olya = createEmployee("Оля", catalogService)
    }

    private fun createEmployee(name: String, catalogService: SalonService): SalonMaster {
        val sm = salonMasterRepository.saveAndFlush(SalonMaster(salon = salon, displayName = name))
        salonMasterScheduleRepository.saveAndFlush(
            SalonMasterSchedule(
                salonMaster = sm,
                dayOfWeek = com.qleex.masters.enums.DayOfWeek.SUNDAY,
                startTime = LocalTime.of(10, 0),
                endTime = LocalTime.of(16, 0),
            ),
        )
        salonMasterServiceRepository.saveAndFlush(
            SalonMasterService(salonMaster = sm, salonService = catalogService, masterService = ownerService),
        )
        return sm
    }

    private fun bookWith(employee: SalonMaster, hour: Int) = salonBookingService.createSalonBooking(
        client,
        CreateSalonBookingDto(
            salonId = salon.id!!,
            salonMasterId = employee.id!!,
            salonServiceId = salonServiceId,
            startsAt = sunday.atTime(hour, 0).atZone(zone).toInstant(),
        ),
    )

    /**
     * Direct persist, bypassing every service-layer guard — exercises the DB constraint alone.
     *
     * `bookingNumber` must come off the sequence: the entity default is 0 and `uq_booking_number`
     * would then reject the SECOND raw insert of any test, making an anti-overlap assertion pass
     * for entirely the wrong reason.
     */
    private fun persistRaw(employee: SalonMaster?, hour: Int, minute: Int = 0): Booking {
        val startsAt = sunday.atTime(hour, minute).atZone(zone).toInstant()
        return bookingRepository.saveAndFlush(
            Booking(
                client = client,
                master = ownerProfile,
                salonMaster = employee,
                service = ownerService,
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(3600),
                status = BookingStatus.PENDING,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )
    }

    /** Fails the test unless [block] trips the named DB constraint — never a neighbouring one. */
    private fun assertViolates(constraint: String, block: () -> Unit) {
        val ex = assertThrows<DataIntegrityViolationException> { block() }
        assertTrue(
            generateSequence<Throwable>(ex) { it.cause }.any { it.message?.contains(constraint) == true },
            "expected a violation of `$constraint`, got: ${ex.message}",
        )
    }

    // ── symptom 1: two employees of one owner, same time ─────────────────────

    @Test
    fun `two different employees of one owner can hold overlapping bookings`() {
        val first = bookWith(anya, 11)
        val second = bookWith(olya, 11)

        assertNotNull(first.id)
        assertNotNull(second.id)
        assertEquals(2, bookingRepository.count())
        // Both really do sit on the owner's master_id — the conflation is still in the schema,
        // it is only no longer read as occupancy.
        assertEquals(
            setOf(ownerProfile.id),
            bookingRepository.findAll().map { it.master.id }.toSet(),
        )
        assertEquals(
            setOf(anya.id, olya.id),
            bookingRepository.findAll().map { it.salonMaster?.id }.toSet(),
        )
    }

    @Test
    fun `the same employee twice at the same time is rejected by the DB constraint, not just code`() {
        persistRaw(anya, 11)

        assertViolates("no_salon_master_double_booking") { persistRaw(anya, 11) }
    }

    // ── symptom 2: the owner's personal calendar ─────────────────────────────

    @Test
    fun `the owner's personal slots are not hidden by an employee's booking`() {
        val elevenOClock = sunday.atTime(11, 0).atZone(zone).toInstant()

        val before = slotAvailabilityService.getAvailableSlots(
            ownerProfile.id!!, sunday, listOf(ownerService.id!!),
        )
        assertTrue(
            before.any { it.startsAt == elevenOClock },
            "precondition: the owner's own 11:00 must be offered; got ${before.map { it.startsAt }}",
        )

        bookWith(anya, 11)

        val after = slotAvailabilityService.getAvailableSlots(
            ownerProfile.id!!, sunday, listOf(ownerService.id!!),
        )
        assertTrue(
            after.any { it.startsAt == elevenOClock },
            "the owner's own 11:00 must survive his employee being busy; got ${after.map { it.startsAt }}",
        )
    }

    @Test
    fun `the owner's own booking and his employee's may sit at the same time`() {
        bookWith(anya, 11)

        // The owner's personal appointment — salon_master_id IS NULL — at the same hour.
        val personal = persistRaw(employee = null, hour = 11)

        assertNotNull(personal.id)
        assertEquals(2, bookingRepository.count())
    }

    @Test
    fun `two personal bookings of the owner overlapping are still rejected by the DB constraint`() {
        persistRaw(employee = null, hour = 11)

        assertViolates("no_master_double_booking") { persistRaw(employee = null, hour = 11, minute = 30) }
    }

    @Test
    fun `a cancelled personal booking still frees the owner's chair`() {
        val first = persistRaw(employee = null, hour = 11)
        first.status = BookingStatus.CANCELLED
        first.cancelledAt = Instant.now()
        bookingRepository.saveAndFlush(first)

        assertNotNull(persistRaw(employee = null, hour = 11).id)
    }
}
