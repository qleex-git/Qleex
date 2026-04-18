package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.entity.UserSavedAddress
import com.qleex.users.enums.Role
import com.qleex.users.enums.SavedAddressLabel
import com.qleex.users.repository.UserSavedAddressRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * Focused contract for the re-bookable-places flow.
 * Gates:
 *   * booking.client == caller (or NotFoundException)
 *   * booking.status == COMPLETED (or BusinessRuleException)
 *   * master has coordinates + non-blank address (or BusinessRuleException)
 *
 * When all pass, a saved address is created with label=OTHER and title
 * "Студия {master.displayName}", coords/accessNotes/landmark copied from
 * the master.
 */
@ExtendWith(MockitoExtension::class)
class UserSavedAddressSaveFromBookingTest {

    @Mock lateinit var repository: UserSavedAddressRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var auditService: AuditService

    private val objectMapper = ObjectMapper()
    private val clock = Clock.fixed(Instant.parse("2026-04-18T10:00:00Z"), ZoneOffset.UTC)

    private lateinit var service: UserSavedAddressService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val otherClientId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    @BeforeEach
    fun setUp() {
        service = UserSavedAddressService(
            repository, bookingRepository, auditService, objectMapper, clock,
        )
    }

    private fun masterProfile(
        address: String? = "Москва, Тверская 7",
        lat: Double? = 55.7650,
        lng: Double? = 37.6050,
    ): MasterProfile {
        val masterUser = testUser(
            id = UUID.fromString("00000000-0000-0000-0000-000000000010"),
            role = Role.MASTER,
            accountContext = AccountContext.MASTER,
        )
        val profile = MasterProfile(
            user = masterUser,
            displayName = "Rose",
            city = "Moscow",
            address = address,
            shortAddress = "Тверская 7",
            latitude = lat,
            longitude = lng,
            precisionLevel = PrecisionLevel.EXACT,
            geoSource = GeoSource.GEOCODER,
            accessNotes = mapOf("entrance" to "3"),
            landmark = "Рядом с м. Тверская",
        )
        val f = MasterProfile::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(profile, masterId)
        return profile
    }

    private fun booking(status: BookingStatus, clientUserId: UUID = clientId, master: MasterProfile = masterProfile()): Booking {
        val client = testUser(id = clientUserId)
        val svc = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        val svcIdField = MasterService::class.java.getDeclaredField("id")
        svcIdField.isAccessible = true
        svcIdField.set(svc, UUID.fromString("00000000-0000-0000-0000-000000000222"))
        val b = Booking(
            client = client,
            master = master,
            service = svc,
            startsAt = Instant.parse("2026-04-17T10:00:00Z"),
            endsAt = Instant.parse("2026-04-17T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = svc.priceKopecks,
            depositPercentSnapshot = 20,
        )
        val f = Booking::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(b, bookingId)
        return b
    }

    @Test
    fun `saves master studio for COMPLETED booking owned by caller`() {
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(booking(BookingStatus.COMPLETED)))
        doAnswer { inv ->
            (inv.arguments[0] as UserSavedAddress).also { ent ->
                val field = UserSavedAddress::class.java.getDeclaredField("id")
                field.isAccessible = true; field.set(ent, UUID.randomUUID())
            }
        }.whenever(repository).save(any())

        val result = service.saveFromBooking(caller, bookingId)

        assertEquals(SavedAddressLabel.OTHER, result.label)
        assertEquals("Студия Rose", result.title)
        assertEquals("Москва, Тверская 7", result.address)
        assertEquals(55.7650, result.latitude)
        assertEquals(37.6050, result.longitude)
        assertNotNull(result.accessNotes)
        assertEquals("3", result.accessNotes!!["entrance"])
        assertEquals("Рядом с м. Тверская", result.landmark)
    }

    @Test
    fun `cross-user booking returns NotFoundException`() {
        val caller = testUser(id = otherClientId)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(booking(BookingStatus.COMPLETED, clientUserId = clientId)))

        assertThrows<NotFoundException> { service.saveFromBooking(caller, bookingId) }
    }

    @Test
    fun `missing booking returns NotFoundException`() {
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> { service.saveFromBooking(caller, bookingId) }
    }

    @Test
    fun `PENDING booking refuses to save`() {
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(booking(BookingStatus.PENDING)))

        assertThrows<BusinessRuleException> { service.saveFromBooking(caller, bookingId) }
    }

    @Test
    fun `CONFIRMED booking (not yet completed) refuses to save`() {
        // The client can see the address via the booking gate, but
        // saving as a re-bookable place requires an actual visit.
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(booking(BookingStatus.CONFIRMED)))

        assertThrows<BusinessRuleException> { service.saveFromBooking(caller, bookingId) }
    }

    @Test
    fun `CANCELLED booking refuses to save (privacy revoke)`() {
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(booking(BookingStatus.CANCELLED)))

        assertThrows<BusinessRuleException> { service.saveFromBooking(caller, bookingId) }
    }

    @Test
    fun `master without coordinates refuses to save`() {
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId)).thenReturn(
            Optional.of(booking(BookingStatus.COMPLETED, master = masterProfile(lat = null, lng = null))),
        )

        assertThrows<BusinessRuleException> { service.saveFromBooking(caller, bookingId) }
    }

    @Test
    fun `master with blank address refuses to save`() {
        val caller = testUser(id = clientId)
        whenever(bookingRepository.findById(bookingId)).thenReturn(
            Optional.of(booking(BookingStatus.COMPLETED, master = masterProfile(address = "   "))),
        )

        assertThrows<BusinessRuleException> { service.saveFromBooking(caller, bookingId) }
    }
}
