package com.qleex.masters

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.enums.DayOfWeek
import java.time.LocalTime

/**
 * Shape rules for a WHOLE weekly schedule payload.
 *
 * Both schedule endpoints (`PUT /app/masters/me/schedule` and the salon-master twin
 * `PUT /app/salons/me/masters/{id}/schedule`) are REPLACE, not patch: the entire week
 * arrives in one request, so every rule here is decidable from the payload alone —
 * no stored state is consulted and no previously-saved week can be invalidated by it.
 *
 * What is legal:
 *  - several windows on ONE weekday — that IS a split day, and it is the whole reason
 *    there is no uniqueness constraint on `day_of_week`;
 *  - windows that TOUCH (`13:00–14:00` + `14:00–15:00`) — a zero-gap split day. The
 *    slot engine treats a window as half-open (a booking ending at 14:00 does not
 *    collide with one starting at 14:00), so touching endpoints describe exactly the
 *    same bookable set as one merged `13:00–15:00` window.
 *
 * What is not:
 *  - a window that does not advance (`end <= start`), including a zero-length one;
 *  - two windows of the same weekday that genuinely overlap, duplicates included.
 *    `SlotEngine.findSlotsForDay` steps each window independently, so overlapping
 *    windows make the same candidate start be emitted twice — the master sees phantom
 *    duplicate slots in their own calendar and `SlotScoring`'s gap score is computed
 *    against a window the booking may not even belong to.
 *
 * Deliberately a `BusinessRuleException` (→ 409), not bean validation (→ 400
 * `VALIDATION_ERROR`): it is the same class of defect as the pre-existing
 * `end > start` check that lives here, the message names the weekday and the two
 * offending windows (the master reads it verbatim), and a Jakarta class-level
 * constraint could not produce that message without duplicating the logic.
 *
 * Nothing here interacts with date exceptions, `CUSTOM_HOURS` or recurring breaks:
 * those live in their own tables, are keyed by DATE (not weekday), and the engine
 * either REPLACES the weekly windows with them (`CUSTOM_HOURS` / `DAY_OFF`) or
 * subtracts them as blocks (recurring breaks). None of them can be expressed as, or
 * collide with, a weekly window.
 */
object WeeklyScheduleValidator {

    data class Window(val dayOfWeek: DayOfWeek, val start: LocalTime, val end: LocalTime)

    fun validate(windows: List<Window>) {
        windows.forEach { w ->
            if (!w.end.isAfter(w.start)) {
                throw BusinessRuleException(
                    "Время окончания должно быть позже начала (${w.dayOfWeek.russianName()})",
                )
            }
        }

        windows.groupBy { it.dayOfWeek }.forEach { (day, dayWindows) ->
            if (dayWindows.size < 2) return@forEach
            val sorted = dayWindows.sortedWith(compareBy({ it.start }, { it.end }))
            // Running maximum end, not the immediate neighbour's: with windows sorted by
            // start, a wide early window (09:00–18:00) can swallow LATER pairs that look
            // disjoint next to each other (10:00–11:00, 12:00–13:00).
            var widest = sorted.first()
            for (current in sorted.drop(1)) {
                if (current.start < widest.end) {
                    throw BusinessRuleException(
                        "Рабочие окна в один день пересекаются (${day.russianName()}): " +
                            "${format(widest)} и ${format(current)}",
                    )
                }
                if (current.end > widest.end) widest = current
            }
        }
    }

    private fun format(w: Window): String = "${w.start}–${w.end}"
}

internal fun DayOfWeek.russianName(): String = when (this) {
    DayOfWeek.MONDAY -> "понедельник"
    DayOfWeek.TUESDAY -> "вторник"
    DayOfWeek.WEDNESDAY -> "среда"
    DayOfWeek.THURSDAY -> "четверг"
    DayOfWeek.FRIDAY -> "пятница"
    DayOfWeek.SATURDAY -> "суббота"
    DayOfWeek.SUNDAY -> "воскресенье"
}
