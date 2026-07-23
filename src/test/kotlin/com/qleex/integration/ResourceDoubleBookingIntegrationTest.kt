package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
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

    private val zone: ZoneId = ZoneId.of("Europe/Moscow")
    private val sunday: LocalDate = LocalDate.now(zone)
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))

    private lateinit var client: User
    private lateinit var ownerProfile: MasterProfile
    private lateinit var ownerService: MasterService
    private lateinit var salon: Salon
    private lateinit var roomA: SalonResource
    private lateinit var roomB: SalonResource

    @BeforeEach
    fun setUp() {
        val ownerUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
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
}
