package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant

/**
 * Real-Postgres contract for the rolling-30d COMPLETED-visit denorm refresh
 * (B1). Proves the exact semantics the reviewer required — COMPLETED only,
 * bounded both sides (no future bookings), zeroing of drop-outs, and delta-write
 * (unchanged rows not rewritten) — which a mocked repository cannot.
 */
class MasterBookingCountRefresherIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var bookingRepository: BookingRepository

    private val now: Instant = Instant.now()

    private fun newMaster(name: String): MasterProfile {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        return masterProfileRepository.save(MasterProfile(user = user, displayName = name, city = "Москва"))
    }

    private fun newService(master: MasterProfile): MasterService =
        masterServiceRepository.save(MasterService(master = master, name = "Свет", priceKopecks = 100000, durationMinutes = 60))

    private fun newClient(): User = userRepository.save(User(role = Role.CLIENT))

    private fun booking(
        master: MasterProfile,
        service: MasterService,
        client: User,
        status: BookingStatus,
        startsAt: Instant,
        completedAt: Instant?,
        number: Long,
    ): Booking = bookingRepository.save(
        Booking(
            client = client, master = master, service = service,
            startsAt = startsAt, endsAt = startsAt.plus(Duration.ofHours(1)),
            status = status, bookingNumber = number, completedAt = completedAt,
        ),
    )

    @Test
    fun `counts only COMPLETED visits inside the trailing 30 days`() {
        val master = newMaster("A")
        val svc = newService(master)
        val client = newClient()
        // 2 in-window COMPLETED
        booking(master, svc, client, BookingStatus.COMPLETED, now.minus(Duration.ofDays(5)), now.minus(Duration.ofDays(5)), 1)
        booking(master, svc, client, BookingStatus.COMPLETED, now.minus(Duration.ofDays(10)), now.minus(Duration.ofDays(10)), 2)
        // out-of-window COMPLETED (40d ago) — excluded
        booking(master, svc, client, BookingStatus.COMPLETED, now.minus(Duration.ofDays(40)), now.minus(Duration.ofDays(40)), 3)
        // future CONFIRMED — excluded (not COMPLETED, no completed_at)
        booking(master, svc, client, BookingStatus.CONFIRMED, now.plus(Duration.ofDays(2)), null, 4)

        masterProfileRepository.refreshBookings30dCounts()
        masterProfileRepository.zeroStaleBookings30dCounts()

        assertEquals(2, masterProfileRepository.findById(master.id!!).orElseThrow().bookings30dCount)
    }

    @Test
    fun `zeroes a master who dropped out of the window`() {
        val master = newMaster("B").apply { bookings30dCount = 5 }
        masterProfileRepository.save(master)

        masterProfileRepository.refreshBookings30dCounts()
        masterProfileRepository.zeroStaleBookings30dCounts()

        assertEquals(0, masterProfileRepository.findById(master.id!!).orElseThrow().bookings30dCount)
    }

    @Test
    fun `delta-write — a second refresh updates zero rows`() {
        val master = newMaster("C")
        val svc = newService(master)
        val client = newClient()
        booking(master, svc, client, BookingStatus.COMPLETED, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(3)), 10)

        val firstRun = masterProfileRepository.refreshBookings30dCounts()
        assertEquals(1, firstRun)
        assertEquals(1, masterProfileRepository.findById(master.id!!).orElseThrow().bookings30dCount)

        // Nothing changed → IS DISTINCT FROM filter writes no rows.
        val secondRun = masterProfileRepository.refreshBookings30dCounts()
        assertEquals(0, secondRun)
    }
}
