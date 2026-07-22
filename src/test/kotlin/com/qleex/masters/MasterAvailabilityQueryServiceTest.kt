package com.qleex.masters

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.dto.DayAvailabilityDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Optional
import java.util.UUID

/**
 * feature #13 — FULLY_BOOKED only applies to masters with a daily cap; everyone else stays on the
 * schedule-only OPEN/CLOSED path and the booking load must never run for them. The day-count uses
 * the same overlap predicate as the slot engine, so a booking spanning midnight counts on both days.
 *
 * Entities are constructed (not mocked) + id set via reflection — the repo-wide pattern (see
 * MasterCatalogAvailabilityTest); the JPA getters are not cleanly Mockito-stubbable.
 */
class MasterAvailabilityQueryServiceTest {
    private val masterProfileRepository: MasterProfileRepository = mock()
    private val masterScheduleRepository: MasterScheduleRepository = mock()
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository = mock()
    private val bookingRepository: BookingRepository = mock()

    private val service = MasterAvailabilityQueryService(
        masterProfileRepository,
        masterScheduleRepository,
        masterScheduleExceptionRepository,
        bookingRepository,
    )

    private val zone: ZoneId = ZoneId.of("Europe/Moscow")
    private val day: LocalDate = LocalDate.of(2026, 6, 22)
    private val masterId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000b1"), role = Role.MASTER)
    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000c1"), role = Role.CLIENT)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    // cap is derived: maxBookingsPerDay set + default profileType INDIVIDUAL → effectiveDailyBookingCap.
    private fun master(cap: Int?): MasterProfile {
        val p = MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "Europe/Moscow", maxBookingsPerDay = cap)
        setId(p, masterId)
        return p
    }

    // A 09:00–18:00 weekly row for the given date's weekday → resolveDayAvailability marks it open.
    private fun workingDay(date: LocalDate, master: MasterProfile): MasterSchedule {
        val s = MasterSchedule(master = master, dayOfWeek = DayOfWeek.valueOf(date.dayOfWeek.name), startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))
        setId(s, UUID.randomUUID())
        return s
    }

    private fun booking(master: MasterProfile, start: Instant, end: Instant): Booking {
        val svc = MasterService(master = master, name = "S", priceKopecks = 200000L, durationMinutes = 60, category = ServiceCategory.HAIRCUTS)
        setId(svc, UUID.randomUUID())
        val b = Booking(client = clientUser, master = master, service = svc, startsAt = start, endsAt = end, servicePriceSnapshotKopecks = 200000L)
        setId(b, UUID.randomUUID())
        return b
    }

    private fun at(date: LocalDate, hour: Int): Instant = date.atTime(hour, 0).atZone(zone).toInstant()

    private fun stubNoExceptions() {
        whenever(masterScheduleExceptionRepository.findAllByMasterIdAndExceptionDateBetween(any(), any(), any()))
            .thenReturn(emptyList())
    }

    @Test
    fun `capped working day at cap reports FULLY_BOOKED`() {
        val m = master(cap = 3)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(m))
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(listOf(workingDay(day, m)))
        stubNoExceptions()
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any())).thenReturn(
            listOf(booking(m, at(day, 9), at(day, 10)), booking(m, at(day, 10), at(day, 11)), booking(m, at(day, 11), at(day, 12))),
        )

        val result = service.getPublicAvailability(masterId, day, day)
        assertEquals(DayAvailabilityDto.DayStatus.FULLY_BOOKED, result.single().status)
    }

    @Test
    fun `capped working day under cap reports OPEN`() {
        val m = master(cap = 3)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(m))
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(listOf(workingDay(day, m)))
        stubNoExceptions()
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any())).thenReturn(
            listOf(booking(m, at(day, 9), at(day, 10)), booking(m, at(day, 10), at(day, 11))),
        )

        val result = service.getPublicAvailability(masterId, day, day)
        assertEquals(DayAvailabilityDto.DayStatus.OPEN, result.single().status)
    }

    @Test
    fun `day with no schedule reports CLOSED`() {
        val m = master(cap = 3)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(m))
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        stubNoExceptions()
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any())).thenReturn(emptyList())

        val result = service.getPublicAvailability(masterId, day, day)
        assertEquals(DayAvailabilityDto.DayStatus.CLOSED, result.single().status)
    }

    @Test
    fun `master without a cap is never FULLY_BOOKED and never loads bookings`() {
        val m = master(cap = null)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(m))
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(listOf(workingDay(day, m)))
        stubNoExceptions()

        val result = service.getPublicAvailability(masterId, day, day)
        assertEquals(DayAvailabilityDto.DayStatus.OPEN, result.single().status)
        verify(bookingRepository, never()).findPersonalNonCancelledForMastersInRange(any(), any(), any())
    }

    @Test
    fun `a booking spanning midnight counts toward both local days`() {
        val next = day.plusDays(1)
        val m = master(cap = 1)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(m))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(workingDay(day, m), workingDay(next, m)))
        stubNoExceptions()
        // 23:00 `day` → 01:00 `next` (MSK) overlaps both local days; with cap=1 both are FULLY_BOOKED.
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(listOf(booking(m, at(day, 23), at(next, 1))))

        val result = service.getPublicAvailability(masterId, day, next)
        assertEquals(DayAvailabilityDto.DayStatus.FULLY_BOOKED, result[0].status)
        assertEquals(DayAvailabilityDto.DayStatus.FULLY_BOOKED, result[1].status)
    }
}
