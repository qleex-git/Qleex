package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonResource
import com.qleex.salons.enums.SalonResourceKind
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonResourceRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * V87 — a salon resource (room / chair / equipment) cannot hold two overlapping
 * bookings, enforced by the partial EXCLUDE `no_resource_double_booking` against a
 * real PostgreSQL. Mirrors [SeparateSalonCalendarsIntegrationTest]: we persist raw
 * bookings, bypassing every service guard, so the DB constraint alone is exercised.
 *
 * The guard is orthogonal to the master/salon-master guards: it keys on
 * `salon_resource_id` and its predicate excludes null resources, so ordinary
 * (non-resource) bookings never touch it.
 */
class ResourceDoubleBookingIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var salonRepository: SalonRepository

    @Autowired lateinit var salonResourceRepository: SalonResourceRepository

    @Autowired lateinit var bookingRepository: BookingRepository

    @Autowired lateinit var salonBookingService: com.qleex.salons.SalonBookingService

    private val zone: ZoneId = ZoneId.of("Europe/Moscow")
    private val sunday: LocalDate = LocalDate.now(zone)
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))

    private lateinit var client: User
    private lateinit var ownerUser: User
    private lateinit var ownerProfile: MasterProfile
    private lateinit var ownerService: MasterService
    private lateinit var salon: Salon
    private lateinit var roomA: SalonResource
    private lateinit var roomB: SalonResource

    @BeforeEach
    fun setUp() {
        ownerUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        client = userRepository.save(User(role = Role.CLIENT))

        masterProfileService.createProfile(
            ownerUser,
            UpsertMasterProfileDto(displayName = "Владелец", city = "Moscow", timezone = zone.id),
        )
        val created = masterServiceCrudService.addService(
            ownerUser,
            CreateMasterServiceDto(title = "Стрижка", price = 3000, durationMinutes = 60),
        )
        ownerProfile = masterProfileRepository.findByUserId(ownerUser.id!!)!!
        ownerService = masterServiceRepository.findById(created.id).orElseThrow()

        salon = salonRepository.saveAndFlush(Salon(name = "Тест-салон", owner = ownerUser, city = "Moscow"))
        roomA = salonResourceRepository.saveAndFlush(
            SalonResource(salon = salon, name = "Кабинет A", kind = SalonResourceKind.ROOM),
        )
        roomB = salonResourceRepository.saveAndFlush(
            SalonResource(salon = salon, name = "Кабинет B", kind = SalonResourceKind.ROOM),
        )
    }

    /**
     * Direct persist, bypassing service-layer guards. `bookingNumber` must come off the
     * sequence — the entity default of 0 would trip `uq_booking_number` on the second raw
     * insert and pass an anti-overlap assertion for the wrong reason.
     */
    private fun persistRaw(resource: SalonResource?, hour: Int, minute: Int = 0, durationMin: Long = 60): Booking {
        val startsAt = sunday.atTime(hour, minute).atZone(zone).toInstant()
        return bookingRepository.saveAndFlush(
            Booking(
                client = client,
                master = ownerProfile,
                salonResource = resource,
                service = ownerService,
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(durationMin * 60),
                status = BookingStatus.PENDING,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )
    }

    private fun assertViolates(constraint: String, block: () -> Unit) {
        val ex = assertThrows<DataIntegrityViolationException> { block() }
        assertTrue(
            generateSequence<Throwable>(ex) { it.cause }.any { it.message?.contains(constraint) == true },
            "expected a violation of `$constraint`, got: ${ex.message}",
        )
    }

    @Test
    fun `the same resource twice at overlapping times is rejected by the DB constraint`() {
        persistRaw(roomA, 11)
        assertViolates("no_resource_double_booking") { persistRaw(roomA, 11, minute = 30) }
    }

    @Test
    fun `two different resources at the same time are both allowed`() {
        val first = persistRaw(roomA, 11)
        val second = persistRaw(roomB, 11)

        assertNotNull(first.id)
        assertNotNull(second.id)
        assertEquals(2, bookingRepository.count())
    }

    @Test
    fun `touching bookings on one resource are a legal back-to-back, not an overlap`() {
        val first = persistRaw(roomA, 11) // 11:00–12:00
        val second = persistRaw(roomA, 12) // 12:00–13:00 — half-open range, no overlap

        assertNotNull(first.id)
        assertNotNull(second.id)
        assertEquals(2, bookingRepository.count())
    }

    @Test
    fun `a resource booking and a resource-less booking at the same time do not conflict`() {
        val withResource = persistRaw(roomA, 11)
        val withoutResource = persistRaw(resource = null, hour = 11)

        assertNotNull(withResource.id)
        assertNotNull(withoutResource.id)
        assertEquals(2, bookingRepository.count())
    }

    @Test
    fun `a cancelled booking frees the resource`() {
        val first = persistRaw(roomA, 11)
        first.status = BookingStatus.CANCELLED
        first.cancelledAt = Instant.now()
        bookingRepository.saveAndFlush(first)

        assertNotNull(persistRaw(roomA, 11).id)
    }

    // ── service layer: reassign endpoint (SalonBookingService.setBookingResource) ──────

    @Test
    fun `setBookingResource assigns, reassigns and clears the resource`() {
        val booking = persistRaw(resource = null, hour = 11)

        val assigned = salonBookingService.setBookingResource(ownerUser, booking.id!!, roomA.id)
        assertEquals(roomA.id, assigned.salonResourceId)
        assertEquals("Кабинет A", assigned.salonResourceName)

        val reassigned = salonBookingService.setBookingResource(ownerUser, booking.id!!, roomB.id)
        assertEquals(roomB.id, reassigned.salonResourceId)

        val cleared = salonBookingService.setBookingResource(ownerUser, booking.id!!, null)
        assertNull(cleared.salonResourceId)
    }

    @Test
    fun `setBookingResource rejects a resource already busy with a friendly message`() {
        persistRaw(roomA, 11) // roomA occupied 11:00–12:00
        val other = persistRaw(resource = null, hour = 11) // same time, no resource yet

        val ex = assertThrows<BusinessRuleException> {
            salonBookingService.setBookingResource(ownerUser, other.id!!, roomA.id)
        }
        assertTrue(ex.message!!.contains("занят"), "got: ${ex.message}")
    }

    @Test
    fun `setBookingResource refuses a resource from another salon`() {
        val otherOwner = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val otherSalon = salonRepository.saveAndFlush(Salon(name = "Чужой", owner = otherOwner, city = "Moscow"))
        val foreignRoom = salonResourceRepository.saveAndFlush(
            SalonResource(salon = otherSalon, name = "Чужой кабинет", kind = SalonResourceKind.ROOM),
        )
        val booking = persistRaw(resource = null, hour = 11)

        assertThrows<NotFoundException> {
            salonBookingService.setBookingResource(ownerUser, booking.id!!, foreignRoom.id)
        }
    }
}
