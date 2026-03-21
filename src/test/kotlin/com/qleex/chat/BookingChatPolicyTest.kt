package com.qleex.chat

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class BookingChatPolicyTest {

    private val policy = BookingChatPolicy()

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(status: BookingStatus, completedAt: Instant? = null): Booking {
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(master, masterId)
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, serviceId)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status, servicePriceSnapshotKopecks = 200000, depositPercentSnapshot = 20,
        )
        booking.completedAt = completedAt
        setId(booking, bookingId)
        return booking
    }

    @Test
    fun `isParticipant returns true for client`() {
        assertTrue(policy.isParticipant(clientUser, testBooking(BookingStatus.CONFIRMED)))
    }

    @Test
    fun `isParticipant returns true for master`() {
        assertTrue(policy.isParticipant(masterUser, testBooking(BookingStatus.CONFIRMED)))
    }

    @Test
    fun `isParticipant returns false for outsider`() {
        val outsider = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"))
        assertFalse(policy.isParticipant(outsider, testBooking(BookingStatus.CONFIRMED)))
    }

    @Test
    fun `canWrite returns true for CONFIRMED`() {
        assertTrue(policy.canWrite(clientUser, testBooking(BookingStatus.CONFIRMED), Instant.now()))
    }

    @Test
    fun `canWrite returns true for CLIENT_ARRIVED`() {
        assertTrue(policy.canWrite(clientUser, testBooking(BookingStatus.CLIENT_ARRIVED), Instant.now()))
    }

    @Test
    fun `canWrite returns true for COMPLETED within 24h`() {
        val completedAt = Instant.now().minusSeconds(3600)
        assertTrue(policy.canWrite(clientUser, testBooking(BookingStatus.COMPLETED, completedAt), Instant.now()))
    }

    @Test
    fun `canWrite returns false for COMPLETED over 24h`() {
        val completedAt = Instant.now().minusSeconds(25 * 3600)
        assertFalse(policy.canWrite(clientUser, testBooking(BookingStatus.COMPLETED, completedAt), Instant.now()))
    }

    @Test
    fun `canWrite returns false for PENDING`() {
        assertFalse(policy.canWrite(clientUser, testBooking(BookingStatus.PENDING), Instant.now()))
    }

    @Test
    fun `canWrite returns false for CANCELLED`() {
        assertFalse(policy.canWrite(clientUser, testBooking(BookingStatus.CANCELLED), Instant.now()))
    }

    @Test
    fun `isChatAvailable true for CONFIRMED`() {
        assertTrue(policy.isChatAvailable(testBooking(BookingStatus.CONFIRMED), Instant.now()))
    }

    @Test
    fun `isChatAvailable false for PENDING`() {
        assertFalse(policy.isChatAvailable(testBooking(BookingStatus.PENDING), Instant.now()))
    }

    @Test
    fun `senderRole returns CLIENT for client user`() {
        assertEquals("CLIENT", policy.senderRole(clientUser, testBooking(BookingStatus.CONFIRMED)))
    }

    @Test
    fun `senderRole returns MASTER for master user`() {
        assertEquals("MASTER", policy.senderRole(masterUser, testBooking(BookingStatus.CONFIRMED)))
    }
}
