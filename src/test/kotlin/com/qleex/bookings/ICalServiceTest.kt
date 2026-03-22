package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ICalServiceTest {

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
    private val service = ICalService(clock)

    /** Unfold RFC 5545 continuation lines (CRLF + SPACE) for assertion convenience. */
    private fun unfold(ics: String): String = ics.replace("\r\n ", "")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(
        clientRequest: String? = null,
        address: String? = null,
    ): Booking {
        val masterUser = testUser(id = UUID.randomUUID(), role = Role.MASTER)
        val master = MasterProfile(user = masterUser, displayName = "Анна", city = "Москва", address = address)
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val ms = MasterService(master = master, name = "Маникюр", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val client = testUser(id = UUID.randomUUID(), role = Role.CLIENT)
        val booking = Booking(
            client = client, master = master, service = ms,
            startsAt = Instant.parse("2025-06-15T10:00:00Z"),
            endsAt = Instant.parse("2025-06-15T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
            bookingNumber = 42,
            clientRequest = clientRequest,
        )
        setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return booking
    }

    @Test
    fun `generates valid VCALENDAR structure`() {
        val ics = String(service.generateIcs(testBooking()), Charsets.UTF_8)
        assertTrue(ics.contains("BEGIN:VCALENDAR"))
        assertTrue(ics.contains("END:VCALENDAR"))
        assertTrue(ics.contains("BEGIN:VEVENT"))
        assertTrue(ics.contains("END:VEVENT"))
        assertTrue(ics.contains("VERSION:2.0"))
    }

    @Test
    fun `SUMMARY includes service name and booking number`() {
        val ics = String(service.generateIcs(testBooking()), Charsets.UTF_8)
        assertTrue(ics.contains("SUMMARY:Маникюр — Q-00042"))
    }

    @Test
    fun `DESCRIPTION includes master name and booking number`() {
        val ics = unfold(String(service.generateIcs(testBooking()), Charsets.UTF_8))
        assertTrue(ics.contains("Мастер: Анна"))
        assertTrue(ics.contains("Запись: Q-00042"))
    }

    @Test
    fun `DESCRIPTION includes clientRequest when present`() {
        val ics = unfold(String(service.generateIcs(testBooking(clientRequest = "Короткие ногти")), Charsets.UTF_8))
        assertTrue(ics.contains("Пожелания: Короткие ногти"))
    }

    @Test
    fun `DESCRIPTION omits clientRequest when null`() {
        val ics = unfold(String(service.generateIcs(testBooking()), Charsets.UTF_8))
        assertFalse(ics.contains("Пожелания"))
    }

    @Test
    fun `escapes special characters in text fields`() {
        val booking = testBooking(clientRequest = "Цвет: красный; форма, квадрат\\овал")
        val ics = unfold(String(service.generateIcs(booking), Charsets.UTF_8))
        assertTrue(ics.contains("красный\\;"))
        assertTrue(ics.contains("форма\\,"))
        assertTrue(ics.contains("квадрат\\\\овал"))
    }

    @Test
    fun `uses CRLF line endings`() {
        val bytes = service.generateIcs(testBooking())
        val text = String(bytes, Charsets.UTF_8)
        assertTrue(text.contains("\r\n"))
        // No bare LF (not preceded by CR)
        val withoutCrlf = text.replace("\r\n", "")
        assertFalse(withoutCrlf.contains("\n"))
    }

    @Test
    fun `uses injected clock for DTSTAMP`() {
        val ics = String(service.generateIcs(testBooking()), Charsets.UTF_8)
        assertTrue(ics.contains("DTSTAMP:20250601T080000Z"))
    }

    @Test
    fun `LOCATION uses address when available`() {
        val ics = unfold(String(service.generateIcs(testBooking(address = "ул. Ленина 10")), Charsets.UTF_8))
        assertTrue(ics.contains("ул. Ленина 10"))
    }

    @Test
    fun `LOCATION falls back to city when no address`() {
        val ics = unfold(String(service.generateIcs(testBooking()), Charsets.UTF_8))
        assertTrue(ics.contains("LOCATION:Москва"))
    }
}
