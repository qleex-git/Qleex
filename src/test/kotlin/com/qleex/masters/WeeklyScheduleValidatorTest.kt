package com.qleex.masters

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.enums.DayOfWeek
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.time.LocalTime

/**
 * Shape contract for a whole-week schedule payload (PUT /app/masters/me/schedule and
 * the salon-master twin are REPLACE, so the entire week arrives in one request).
 *
 * The invariant under test: several windows on ONE day are legal (that IS a split
 * day), touching endpoints are legal (zero-gap split day), but windows that
 * genuinely overlap are not — the engine would otherwise enumerate the same slot
 * twice and the master would see phantom duplicates in their own calendar.
 */
class WeeklyScheduleValidatorTest {

    private fun w(day: DayOfWeek, from: String, to: String) =
        WeeklyScheduleValidator.Window(day, LocalTime.parse(from), LocalTime.parse(to))

    // ── legal shapes ─────────────────────────────────────────────────────────

    @Test
    fun `a plain single window per day passes`() {
        assertDoesNotThrow {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.MONDAY, "09:00", "18:00"),
                    w(DayOfWeek.TUESDAY, "09:00", "18:00"),
                ),
            )
        }
    }

    @Test
    fun `a split day with a lunch gap passes`() {
        assertDoesNotThrow {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.WEDNESDAY, "09:00", "13:00"),
                    w(DayOfWeek.WEDNESDAY, "14:00", "18:00"),
                ),
            )
        }
    }

    @Test
    fun `touching windows are a legal zero-gap split day, not an overlap`() {
        // 13:00-14:00 + 14:00-15:00: the ranges are half-open in the engine
        // (a slot ending at 14:00 does not collide with one starting at 14:00),
        // so this must NOT be rejected.
        assertDoesNotThrow {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.WEDNESDAY, "13:00", "14:00"),
                    w(DayOfWeek.WEDNESDAY, "14:00", "15:00"),
                ),
            )
        }
    }

    @Test
    fun `identical windows on DIFFERENT days do not collide`() {
        assertDoesNotThrow {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.MONDAY, "09:00", "18:00"),
                    w(DayOfWeek.SUNDAY, "09:00", "18:00"),
                ),
            )
        }
    }

    @Test
    fun `an empty payload passes (clearing the week is legal)`() {
        assertDoesNotThrow { WeeklyScheduleValidator.validate(emptyList()) }
    }

    // ── rejected shapes ──────────────────────────────────────────────────────

    @Test
    fun `zero-length window is rejected and names the day`() {
        val ex = assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(listOf(w(DayOfWeek.FRIDAY, "10:00", "10:00")))
        }
        assertEquals("Время окончания должно быть позже начала (пятница)", ex.message)
    }

    @Test
    fun `inverted window is rejected`() {
        assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(listOf(w(DayOfWeek.FRIDAY, "18:00", "09:00")))
        }
    }

    @Test
    fun `partially overlapping windows on the same day are rejected and name the day plus both windows`() {
        val ex = assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.WEDNESDAY, "13:00", "15:00"),
                    w(DayOfWeek.WEDNESDAY, "14:00", "16:00"),
                ),
            )
        }
        assertEquals(
            "Рабочие окна в один день пересекаются (среда): 13:00–15:00 и 14:00–16:00",
            ex.message,
        )
    }

    @Test
    fun `exact duplicate windows are rejected as an overlap`() {
        val ex = assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.MONDAY, "09:00", "18:00"),
                    w(DayOfWeek.MONDAY, "09:00", "18:00"),
                ),
            )
        }
        assertTrue(ex.message!!.contains("понедельник"), "message must name the day: ${ex.message}")
    }

    @Test
    fun `a window fully contained in another is rejected`() {
        assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.THURSDAY, "09:00", "18:00"),
                    w(DayOfWeek.THURSDAY, "12:00", "13:00"),
                ),
            )
        }
    }

    @Test
    fun `an overlap hidden behind a wide earlier window is still caught (running-max, not neighbour-only)`() {
        // Sorted by start: 09:00-18:00, 10:00-11:00, 12:00-13:00.
        // A neighbour-only comparison of the LAST pair (11:00 end vs 12:00 start)
        // would pass; the running maximum end (18:00) is what makes it fail.
        assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.SATURDAY, "10:00", "11:00"),
                    w(DayOfWeek.SATURDAY, "12:00", "13:00"),
                    w(DayOfWeek.SATURDAY, "09:00", "18:00"),
                ),
            )
        }
    }

    @Test
    fun `the zero-length check runs before the overlap check`() {
        // Both defects present — the per-window message is the more actionable one.
        val ex = assertThrows<BusinessRuleException> {
            WeeklyScheduleValidator.validate(
                listOf(
                    w(DayOfWeek.MONDAY, "09:00", "18:00"),
                    w(DayOfWeek.MONDAY, "10:00", "10:00"),
                ),
            )
        }
        assertEquals("Время окончания должно быть позже начала (понедельник)", ex.message)
    }
}
