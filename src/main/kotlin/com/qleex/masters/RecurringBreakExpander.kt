package com.qleex.masters

import com.qleex.bookings.SlotEngine
import com.qleex.bookings.recurring.RecurrencePolicy
import com.qleex.masters.entity.MasterRecurringBreak
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterRecurringBreakRepository
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * T1.5 — turns recurring-break rules into virtual [SlotEngine.TimeBlockSlice]s for a date range, which
 * the slot builders append to their time-block list (so SlotEngine subtracts them like any block) and
 * the booking write-path checks against. Deliberately depends ONLY on the repository + the flag (no
 * MasterProfileService) so the read-heavy slot path doesn't pull in the CRUD service / risk a wiring
 * cycle. Returns empty when the feature is off → every slot path is inert at the default flag value.
 */
@Component
class RecurringBreakExpander(
    private val repository: MasterRecurringBreakRepository,
    private val properties: RecurringBreakProperties,
) {
    /** Expand one master's recurring breaks over [rangeStart, rangeEnd] in the master's [timezone]. */
    fun expandSlices(masterId: UUID, rangeStart: Instant, rangeEnd: Instant, timezone: String): List<SlotEngine.TimeBlockSlice> {
        if (!properties.enabled || !rangeEnd.isAfter(rangeStart)) return emptyList()
        val rules = repository.findAllByMasterId(masterId)
        if (rules.isEmpty()) return emptyList()
        return expand(rules, rangeStart, rangeEnd, timezone)
    }

    /**
     * Batch variant for the multi-master slot services (catalog / any-master next-slot): one query for
     * all rules, expanded per master with that master's timezone. Masters with no rules are omitted.
     */
    fun expandSlicesForMasters(
        masterIds: Collection<UUID>,
        rangeStart: Instant,
        rangeEnd: Instant,
        timezoneByMaster: Map<UUID, String>,
    ): Map<UUID, List<SlotEngine.TimeBlockSlice>> {
        if (!properties.enabled || masterIds.isEmpty() || !rangeEnd.isAfter(rangeStart)) return emptyMap()
        // `it.master.id` reads the FK off the LAZY proxy without initialising it — safe outside a tx.
        val rulesByMaster = repository.findAllByMasterIdIn(masterIds).groupBy { it.master.id!! }
        if (rulesByMaster.isEmpty()) return emptyMap()
        return rulesByMaster.mapValues { (mid, rules) ->
            expand(rules, rangeStart, rangeEnd, timezoneByMaster[mid] ?: "UTC")
        }
    }

    private fun expand(
        rules: List<MasterRecurringBreak>,
        rangeStart: Instant,
        rangeEnd: Instant,
        timezone: String,
    ): List<SlotEngine.TimeBlockSlice> {
        val zone = runCatching { ZoneId.of(timezone) }.getOrDefault(ZoneId.of("UTC"))
        val rulesByDow = rules.groupBy { it.dayOfWeek }
        val slices = mutableListOf<SlotEngine.TimeBlockSlice>()
        var date = rangeStart.atZone(zone).toLocalDate()
        val endDate = rangeEnd.atZone(zone).toLocalDate()
        while (!date.isAfter(endDate)) {
            // java.time.DayOfWeek → com.qleex enum (identical constant names).
            val dow = DayOfWeek.valueOf(date.dayOfWeek.name)
            rulesByDow[dow]?.forEach { rule ->
                val start = RecurrencePolicy.toInstant(date, rule.startTime, timezone)
                val end = RecurrencePolicy.toInstant(date, rule.endTime, timezone)
                if (start < rangeEnd && end > rangeStart) {
                    slices.add(SlotEngine.TimeBlockSlice(start, end))
                }
            }
            date = date.plusDays(1)
        }
        return slices
    }
}
