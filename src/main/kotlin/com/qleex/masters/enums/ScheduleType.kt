package com.qleex.masters.enums

/**
 * How a master's working days are defined (Feature 4).
 *
 * Stored as TEXT with a CHECK (`master_profiles_schedule_type_check`, V90),
 * consistent with every other enum-as-TEXT in the schema.
 */
enum class ScheduleType {
    /** The classic per-weekday grid (`master_schedules` rows). Default — unchanged behaviour. */
    WEEKLY,

    /**
     * A repeating shift rotation (N work / M off) from an anchor date, same hours every
     * work day. Consumed by [com.qleex.bookings.SlotEngine.CyclicSchedule]; the weekly
     * rows are ignored while this is active.
     */
    CYCLIC,
}
