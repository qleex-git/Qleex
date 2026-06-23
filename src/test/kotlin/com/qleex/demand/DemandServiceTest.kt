package com.qleex.demand

import com.qleex.bookings.repository.BookingRepository
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class DemandServiceTest {

    private val masterProfileRepository: MasterProfileRepository = mock()
    private val bookingRepository: BookingRepository = mock()

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val moscow = ZoneId.of("Europe/Moscow")
    private val clock = Clock.fixed(Instant.parse("2026-06-20T12:00:00Z"), ZoneOffset.UTC)

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private lateinit var master: MasterProfile
    private lateinit var service: DemandService

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = BigDecimal.ZERO
        }
        service = DemandService(masterProfileRepository, bookingRepository, clock)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
    }

    private fun at(date: LocalDate, hour: Int): Instant = date.atTime(hour, 0).atZone(moscow).toInstant()

    @Test
    fun `buckets bookings by day-of-week and hour in the master timezone`() {
        val monday = LocalDate.of(2026, 6, 15) // Monday
        val friday = LocalDate.of(2026, 6, 19) // Friday
        whenever(bookingRepository.findStartsAtByMasterSince(eq(masterId), any())).thenReturn(
            listOf(at(monday, 10), at(monday, 10), at(monday, 10), at(monday, 14), at(friday, 18), at(friday, 18)),
        )

        val r = service.getHeatmap(masterUser, 90)

        assertEquals(6, r.totalBookings)
        assertTrue(r.cells.contains(DemandCell(dayOfWeek = 1, hour = 10, count = 3)))
        assertTrue(r.cells.contains(DemandCell(dayOfWeek = 1, hour = 14, count = 1)))
        assertTrue(r.cells.contains(DemandCell(dayOfWeek = 5, hour = 18, count = 2)))
        assertEquals(DemandCell(dayOfWeek = 1, hour = 10, count = 3), r.busiest.first()) // top bucket
        assertEquals(1, r.peakDayOfWeek) // Monday has 4 bookings vs Friday's 2
    }

    @Test
    fun `empty history yields an empty heatmap, not an error`() {
        whenever(bookingRepository.findStartsAtByMasterSince(eq(masterId), any())).thenReturn(emptyList())

        val r = service.getHeatmap(masterUser, 90)

        assertEquals(0, r.totalBookings)
        assertTrue(r.cells.isEmpty())
        assertTrue(r.busiest.isEmpty())
        assertEquals(null, r.peakDayOfWeek)
    }

    @Test
    fun `clamps the window to between 7 and 365 days`() {
        whenever(bookingRepository.findStartsAtByMasterSince(eq(masterId), any())).thenReturn(emptyList())

        assertEquals(7, service.getHeatmap(masterUser, 1).windowDays) // below min → 7
        assertEquals(365, service.getHeatmap(masterUser, 10_000).windowDays) // above max → 365
        assertEquals(90, service.getHeatmap(masterUser, 90).windowDays)
    }
}
