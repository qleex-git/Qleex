package com.qleex.masters.enums

import java.time.LocalTime
import java.util.EnumSet

/**
 * Time-of-day windows for the catalog availability filter (Fresha-style
 * Утро/День/Вечер). Multi-select is OR-combined. Boundaries are evaluated in
 * the *master's* timezone (the catalog is city-scoped), against each free
 * slot's start time.
 *
 * "Ночь" (23:00–06:00) is intentionally excluded — masters don't take beauty
 * appointments overnight, so it would only ever return empty.
 */
enum class TimeOfDay(val start: LocalTime, val endExclusive: LocalTime) {
    MORNING(LocalTime.of(6, 0), LocalTime.of(12, 0)),
    AFTERNOON(LocalTime.of(12, 0), LocalTime.of(17, 0)),
    EVENING(LocalTime.of(17, 0), LocalTime.of(23, 0)),
    ;

    /** True when [t] falls in this window (start inclusive, end exclusive). */
    fun contains(t: LocalTime): Boolean = !t.isBefore(start) && t.isBefore(endExclusive)

    companion object {
        /**
         * Parse a comma-separated token list (e.g. `morning,evening`) into a
         * deterministic [EnumSet] (declaration order → stable `toString()`, which
         * the availability cache key relies on). Unknown tokens are ignored.
         */
        fun parseCsv(raw: String?): EnumSet<TimeOfDay> {
            val set = EnumSet.noneOf(TimeOfDay::class.java)
            if (raw.isNullOrBlank()) return set
            for (token in raw.split(",")) {
                val name = token.trim().uppercase()
                entries.find { it.name == name }?.let { set.add(it) }
            }
            return set
        }
    }
}
