package com.qleex.integration

import com.qleex.bookings.SlotAvailabilityService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterRecurringBreak
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterRecurringBreakRepository
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * T1.5 — real-PG proof that a recurring break (flag ON) is subtracted from the public slot list AND
 * rejected by the booking write-path, keeping listed-vs-bookable consistent. setupMasterWithSchedule
 * gives a MONDAY 9–18 master with a 60-min service; the break is MONDAY 12:00–13:00.
 */
@TestPropertySource(properties = ["app.scheduling.recurring-breaks.enabled=true"])
class RecurringBreakIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var slotAvailabilityService: SlotAvailabilityService
    @Autowired lateinit var recurringBreakRepository: MasterRecurringBreakRepository

    private val zone = ZoneId.of("Europe/Moscow")
    private val monday: LocalDate = LocalDate.now().plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))

    @Test
    fun `recurring break is hidden from slots and rejected at booking time`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        recurringBreakRepository.save(
            MasterRecurringBreak(
                master = master,
                dayOfWeek = DayOfWeek.MONDAY,
                startTime = LocalTime.of(12, 0),
                endTime = LocalTime.of(13, 0),
            ),
        )

        val breakStart = monday.atTime(12, 0).atZone(zone).toInstant()
        val breakEnd = monday.atTime(13, 0).atZone(zone).toInstant()

        val slots = slotAvailabilityService.getAvailableSlots(setup.masterId, monday, listOf(setup.serviceId))

        // Sanity: the day is otherwise open, so SOME slots exist (the break didn't blank the whole day).
        assertTrue(slots.isNotEmpty(), "expected open slots outside the break")
        // No returned slot may overlap the 12:00–13:00 break window.
        assertFalse(
            slots.any { it.startsAt < breakEnd && it.endsAt > breakStart },
            "no slot should overlap the recurring break window",
        )

        // Write-path: booking straight into the break window is rejected (listed-vs-bookable parity).
        assertThrows(BusinessRuleException::class.java) {
            slotAvailabilityService.assertBookable(master, breakStart, monday.atTime(12, 30).atZone(zone).toInstant())
        }
    }
}
