package com.qleex.bookings.dto

import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * Contract test for `BookingMasterDto` address gate.
 *
 * What we verify (CI blocker):
 *   * PENDING    → address/lat/lng/accessNotes null (client hasn't locked in yet)
 *   * CONFIRMED  → exact address + lat/lng + accessNotes released
 *   * ARRIVED    → same as CONFIRMED
 *   * COMPLETED  → same as CONFIRMED
 *   * CANCELLED  → all address fields revoked, even if the client had seen
 *                  them while the booking was active (prevents a client
 *                  from keeping the master's address after cancellation)
 *   * NO_SHOW    → no exact address (master never opened their door)
 *
 * Landmark is always safe to ship — it's the public metro/district label
 * the public catalog already exposes.
 */
class BookingDtoAddressGateTest {

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000111")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000222")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000333")

    private val masterUser = testUser(
        id = UUID.fromString("00000000-0000-0000-0000-000000000010"),
        role = Role.MASTER,
        accountContext = AccountContext.MASTER,
    )

    private val clientUser = testUser(
        id = UUID.fromString("00000000-0000-0000-0000-000000000020"),
    )

    private fun buildBooking(status: BookingStatus): Booking {
        val profile = MasterProfile(
            user = masterUser,
            displayName = "Master",
            city = "Moscow",
            timezone = "Europe/Moscow",
            address = "Москва, Тверская 7",
            shortAddress = "Тверская 7",
            latitude = 55.7650,
            longitude = 37.6050,
            precisionLevel = PrecisionLevel.EXACT,
            geoSource = GeoSource.GEOCODER,
            accessNotes = mapOf("entrance" to "3", "intercom" to "4521"),
            landmark = "Рядом с м. Тверская",
        )
        setId(profile, masterId)

        val svc = MasterService(master = profile, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(svc, serviceId)

        val booking = Booking(
            client = clientUser,
            master = profile,
            service = svc,
            startsAt = Instant.parse("2026-04-18T10:00:00Z"),
            endsAt = Instant.parse("2026-04-18T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = svc.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, bookingId)
        return booking
    }

    private fun dtoFor(status: BookingStatus): BookingMasterDto =
        BookingDto.from(buildBooking(status), now = Instant.now()).master

    @Test
    fun `PENDING hides exact address`() {
        val dto = dtoFor(BookingStatus.PENDING)
        assertNull(dto.address, "PENDING must not leak exact address")
        assertNull(dto.latitude, "PENDING must not leak latitude")
        assertNull(dto.longitude, "PENDING must not leak longitude")
        assertNull(dto.accessNotes, "PENDING must not leak accessNotes (entrance/intercom)")
    }

    @Test
    fun `PENDING still exposes public-safe landmark`() {
        // Landmark and shortAddress-fallback are OK to show so the client
        // knows roughly where the master is located while waiting for
        // confirmation ("Рядом с м. Тверская").
        val dto = dtoFor(BookingStatus.PENDING)
        assertEquals("Рядом с м. Тверская", dto.landmark)
        assertEquals("Рядом с м. Тверская", dto.shortAddress,
            "shortAddress must fall back to landmark or city when exact hidden")
    }

    @Test
    fun `CONFIRMED reveals exact address and accessNotes`() {
        val dto = dtoFor(BookingStatus.CONFIRMED)
        assertEquals("Москва, Тверская 7", dto.address)
        assertEquals(55.7650, dto.latitude)
        assertEquals(37.6050, dto.longitude)
        assertNotNull(dto.accessNotes)
        assertEquals("3", dto.accessNotes!!["entrance"])
        assertEquals("4521", dto.accessNotes!!["intercom"])
        assertEquals("Тверская 7", dto.shortAddress)
    }

    @Test
    fun `CLIENT_ARRIVED reveals exact`() {
        val dto = dtoFor(BookingStatus.CLIENT_ARRIVED)
        assertEquals("Москва, Тверская 7", dto.address)
        assertNotNull(dto.accessNotes)
    }

    @Test
    fun `COMPLETED reveals exact`() {
        val dto = dtoFor(BookingStatus.COMPLETED)
        assertEquals("Москва, Тверская 7", dto.address)
        assertNotNull(dto.accessNotes)
    }

    @Test
    fun `CANCELLED revokes exact address`() {
        val dto = dtoFor(BookingStatus.CANCELLED)
        assertNull(dto.address, "CANCELLED must revoke: client must not keep address after cancel")
        assertNull(dto.latitude)
        assertNull(dto.longitude)
        assertNull(dto.accessNotes)
        // Landmark still safe.
        assertEquals("Рядом с м. Тверская", dto.landmark)
    }

    @Test
    fun `NO_SHOW revokes exact address`() {
        // NO_SHOW means the client never arrived; no reason to preserve
        // the address.
        val dto = dtoFor(BookingStatus.NO_SHOW)
        assertNull(dto.address)
        assertNull(dto.latitude)
        assertNull(dto.accessNotes)
    }

    @Test
    fun `precisionLevel always propagated so client can render PrecisionBadge`() {
        listOf(
            BookingStatus.PENDING, BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED,
            BookingStatus.COMPLETED, BookingStatus.CANCELLED, BookingStatus.NO_SHOW,
        ).forEach { status ->
            assertEquals("EXACT", dtoFor(status).precisionLevel,
                "precisionLevel must be present for all statuses so UI can describe it")
        }
    }

    private fun setId(obj: Any, id: UUID) {
        val f = obj::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(obj, id)
    }
}
