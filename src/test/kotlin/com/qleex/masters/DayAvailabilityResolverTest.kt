package com.qleex.masters

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.enums.ClosedReason
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

class DayAvailabilityResolverTest {

    private val masterUser = testUser(id = UUID.randomUUID(), role = Role.MASTER)

    private fun master(
        vacationStart: LocalDate? = null,
        vacationEnd: LocalDate? = null,
    ): MasterProfile {
        val p = MasterProfile(user = masterUser, displayName = "M", city = "Moscow")
        p.vacationStart = vacationStart
        p.vacationEnd = vacationEnd
        val f = MasterProfile::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(p, UUID.randomUUID())
        return p
    }

    private fun schedule(m: MasterProfile, day: DayOfWeek, start: LocalTime, end: LocalTime) =
        MasterSchedule(master = m, dayOfWeek = day, startTime = start, endTime = end)

    private fun exception(m: MasterProfile, date: LocalDate, type: ScheduleExceptionType,
        start: LocalTime? = null, end: LocalTime? = null) =
        MasterScheduleException(master = m, exceptionDate = date, type = type, startTime = start, endTime = end)

    @Test
    fun `vacation wins over exception`() {
        val m = master(vacationStart = LocalDate.of(2026, 3, 10), vacationEnd = LocalDate.of(2026, 3, 20))
        val date = LocalDate.of(2026, 3, 15)
        val exc = exception(m, date, ScheduleExceptionType.CUSTOM_HOURS, LocalTime.of(10, 0), LocalTime.of(14, 0))

        val result = resolveDayAvailability(m, date, emptyList(), exc)

        assertFalse(result.available)
        assertEquals(ClosedReason.VACATION, result.closedReason)
    }

    @Test
    fun `DAY_OFF returns closed`() {
        val m = master()
        val date = LocalDate.of(2026, 3, 15)
        val exc = exception(m, date, ScheduleExceptionType.DAY_OFF)

        val result = resolveDayAvailability(m, date, emptyList(), exc)

        assertFalse(result.available)
        assertEquals(ClosedReason.DAY_OFF, result.closedReason)
    }

    @Test
    fun `CUSTOM_HOURS returns custom window`() {
        val m = master()
        val date = LocalDate.of(2026, 3, 15)
        val exc = exception(m, date, ScheduleExceptionType.CUSTOM_HOURS, LocalTime.of(12, 0), LocalTime.of(16, 0))

        val result = resolveDayAvailability(m, date, emptyList(), exc)

        assertTrue(result.available)
        assertNull(result.closedReason)
        assertEquals(1, result.windows.size)
        assertEquals(LocalTime.of(12, 0), result.windows[0].start)
        assertEquals(LocalTime.of(16, 0), result.windows[0].end)
    }

    @Test
    fun `no exception falls back to weekly schedule`() {
        val m = master()
        val date = LocalDate.of(2026, 3, 16) // Monday
        val sched = schedule(m, DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(18, 0))

        val result = resolveDayAvailability(m, date, listOf(sched), null)

        assertTrue(result.available)
        assertEquals(1, result.windows.size)
        assertEquals(LocalTime.of(9, 0), result.windows[0].start)
    }

    @Test
    fun `no weekly schedule returns NO_SCHEDULE`() {
        val m = master()
        val date = LocalDate.of(2026, 3, 15)

        val result = resolveDayAvailability(m, date, emptyList(), null)

        assertFalse(result.available)
        assertEquals(ClosedReason.NO_SCHEDULE, result.closedReason)
    }

    // ── Feature 4: cyclic rotation replaces the weekly grid on the WRITE guard + public /availability
    // (both back onto this resolver). These lock the read/write parity the review found broken.

    private fun cyclicMaster(
        workDays: Int = 2, offDays: Int = 2,
        anchor: LocalDate = LocalDate.of(2026, 3, 16),
        start: LocalTime = LocalTime.of(10, 0), end: LocalTime = LocalTime.of(14, 0),
        from: LocalDate? = null, to: LocalDate? = null,
        vacationStart: LocalDate? = null, vacationEnd: LocalDate? = null,
    ): MasterProfile = master(vacationStart, vacationEnd).apply {
        scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC
        cycleWorkDays = workDays; cycleOffDays = offDays
        cycleAnchorDate = anchor; cycleStartTime = start; cycleEndTime = end
        scheduleEffectiveFrom = from; scheduleEffectiveTo = to
    }

    // A weekly row that WOULD open the day — proves any close/open below is the rotation, not weekly.
    private fun mondayNineToSix(m: MasterProfile) = schedule(m, DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(18, 0))

    @Test
    fun `cyclic work day opens the rotation window, replacing the weekly grid`() {
        val m = cyclicMaster() // anchor Mon 03-16 → day 0 = work; rotation 10-14, weekly 9-18
        val result = resolveDayAvailability(m, LocalDate.of(2026, 3, 16), listOf(mondayNineToSix(m)), null)
        assertTrue(result.available)
        assertEquals(LocalTime.of(10, 0), result.windows[0].start) // rotation window, not weekly 09:00
        assertEquals(LocalTime.of(14, 0), result.windows[0].end)
    }

    @Test
    fun `cyclic off day is closed even though the weekly grid would open it`() {
        val m = cyclicMaster() // 2/2 from Mon → Wed 03-18 is position 2 = off
        val weekly = listOf(schedule(m, DayOfWeek.WEDNESDAY, LocalTime.of(9, 0), LocalTime.of(18, 0)))
        val result = resolveDayAvailability(m, LocalDate.of(2026, 3, 18), weekly, null)
        assertFalse(result.available)
        assertEquals(ClosedReason.NO_SCHEDULE, result.closedReason)
    }

    @Test
    fun `cyclic is closed before the anchor even on a phase-working day`() {
        // anchor 03-20; 03-16 is diff -4 → phase 0 (would be work), but it's before the anchor.
        val m = cyclicMaster(anchor = LocalDate.of(2026, 3, 20))
        val result = resolveDayAvailability(m, LocalDate.of(2026, 3, 16), emptyList(), null)
        assertFalse(result.available)
    }

    @Test
    fun `cyclic is closed outside its validity window`() {
        val m = cyclicMaster(from = LocalDate.of(2026, 3, 23)) // work by phase today, but not yet valid
        val result = resolveDayAvailability(m, LocalDate.of(2026, 3, 16), emptyList(), null)
        assertFalse(result.available)
    }

    @Test
    fun `vacation and DAY_OFF exception override a cyclic work day`() {
        val onVac = cyclicMaster(vacationStart = LocalDate.of(2026, 3, 16), vacationEnd = LocalDate.of(2026, 3, 16))
        assertEquals(ClosedReason.VACATION, resolveDayAvailability(onVac, LocalDate.of(2026, 3, 16), emptyList(), null).closedReason)

        val m = cyclicMaster()
        val dayOff = exception(m, LocalDate.of(2026, 3, 16), ScheduleExceptionType.DAY_OFF)
        assertEquals(ClosedReason.DAY_OFF, resolveDayAvailability(m, LocalDate.of(2026, 3, 16), emptyList(), dayOff).closedReason)
    }

    @Test
    fun `vacation and custom hours - vacation wins`() {
        val m = master(vacationStart = LocalDate.of(2026, 3, 1), vacationEnd = LocalDate.of(2026, 3, 31))
        val date = LocalDate.of(2026, 3, 15)
        val exc = exception(m, date, ScheduleExceptionType.CUSTOM_HOURS, LocalTime.of(10, 0), LocalTime.of(14, 0))
        val sched = schedule(m, DayOfWeek.SUNDAY, LocalTime.of(9, 0), LocalTime.of(18, 0))

        val result = resolveDayAvailability(m, date, listOf(sched), exc)

        assertFalse(result.available)
        assertEquals(ClosedReason.VACATION, result.closedReason)
    }
}
