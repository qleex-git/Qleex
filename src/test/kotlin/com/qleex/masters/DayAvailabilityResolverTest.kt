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
