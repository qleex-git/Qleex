package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ScheduleType
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * Real-Postgres contract for the `availableToday` catalog pre-filter's CYCLIC branch
 * (Feature 4). A cyclic master has NO `master_schedules` rows, so before this the coarse
 * DB filter silently HID a working cyclic master from the "свободно сегодня" list — a
 * documented degraded-mode caveat. The native rotation predicate must now match
 * [com.qleex.bookings.SlotEngine.CyclicSchedule.isWorkingDay] + isWithinValidity exactly;
 * a mocked repository cannot prove the SQL modulo/validity behaves, so this exercises real PG.
 *
 * `today` is 2026-06-01 (Monday) throughout; anchors are placed relative to it so the test
 * is deterministic without a clock.
 */
class MasterCatalogCyclicAvailabilityIntegrationTest : AbstractIntegrationTest() {

    private val today: LocalDate = LocalDate.of(2026, 6, 1) // Monday

    private fun cyclicMaster(
        name: String,
        workDays: Int,
        offDays: Int,
        anchor: LocalDate,
        effectiveFrom: LocalDate? = null,
        effectiveTo: LocalDate? = null,
    ): MasterProfile {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        return masterProfileRepository.save(
            MasterProfile(user = user, displayName = name, city = "Москва").apply {
                scheduleType = ScheduleType.CYCLIC
                cycleWorkDays = workDays
                cycleOffDays = offDays
                cycleAnchorDate = anchor
                cycleStartTime = LocalTime.of(9, 0)
                cycleEndTime = LocalTime.of(18, 0)
                scheduleEffectiveFrom = effectiveFrom
                scheduleEffectiveTo = effectiveTo
            },
        )
    }

    private fun weeklyMasterNoSchedule(name: String): MasterProfile {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        // WEEKLY default, but no master_schedules rows persisted → never available today.
        return masterProfileRepository.save(MasterProfile(user = user, displayName = name, city = "Москва"))
    }

    private fun availableTodayNames(): List<String> =
        masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false,
            availableToday = true,
            today = today,
            todayDow = "MONDAY",
        ).map { it.getDisplayName() }

    @Test
    fun `cyclic master working today is surfaced, off-day and weekly-no-schedule are not`() {
        // 2/2 rotation, anchor = today → position 0 in cycle → WORK day.
        cyclicMaster("On today", workDays = 2, offDays = 2, anchor = today)
        // 2/2 rotation, anchor = today-2 → position 2 of 4 → OFF day.
        cyclicMaster("Off today", workDays = 2, offDays = 2, anchor = today.minusDays(2))
        // WEEKLY with no schedule rows → coarse filter must still exclude it.
        weeklyMasterNoSchedule("Weekly no schedule")

        assertEquals(listOf("On today"), availableTodayNames())
    }

    @Test
    fun `rotation before the anchor is not yet started`() {
        // Anchor is in the future → today is before day 0 → not started (mirrors isWorkingDay's
        // `date.isBefore(anchor)` guard and the FE preview's `started = diff >= 0`).
        cyclicMaster("Future anchor", workDays = 5, offDays = 2, anchor = today.plusDays(1))
        assertEquals(emptyList<String>(), availableTodayNames())
    }

    @Test
    fun `validity window bounds the rotation`() {
        // Works by rotation today, but the schedule's validity window has already ended.
        cyclicMaster(
            "Expired window", workDays = 5, offDays = 2, anchor = today.minusDays(10),
            effectiveTo = today.minusDays(1),
        )
        // Works by rotation today, but the window has not started yet.
        cyclicMaster(
            "Not yet active", workDays = 5, offDays = 2, anchor = today.minusDays(10),
            effectiveFrom = today.plusDays(1),
        )
        // Works by rotation today and today is inside the window.
        cyclicMaster(
            "Within window", workDays = 5, offDays = 2, anchor = today.minusDays(10),
            effectiveFrom = today.minusDays(5), effectiveTo = today.plusDays(5),
        )

        assertEquals(listOf("Within window"), availableTodayNames())
    }
}
