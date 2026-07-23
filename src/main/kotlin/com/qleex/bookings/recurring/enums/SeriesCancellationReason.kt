package com.qleex.bookings.recurring.enums

enum class SeriesCancellationReason {
    CLIENT_REQUEST,
    MASTER_REQUEST,
    MASTER_INACTIVE,
    SERVICE_INACTIVE,
    NO_SHOW_POLICY,
    NATURAL_EXPIRY,
    UNGENERATABLE,
    SCHEDULE_CHANGED,

    /** The master added the client to their «чёрный список» (F2) — the series stops silently. */
    CLIENT_BLOCKED,
    ;

    companion object {
        /**
         * PR-14 review-fix HIGH-1 — single source of truth for cancellation
         * reasons that produce NO user-facing notification on either channel
         * (TG via [com.qleex.bot.NotificationService.notifyRecurringSeriesCancelled],
         * email via
         * [com.qleex.notifications.content.NotificationContentBuilder.buildRecurringSeriesCancelledEmail]).
         *
         * Both consumers must check this set for their early-exit. Adding a
         * new reason that should NOT notify? Add it here. Adding a new reason
         * that SHOULD notify? Add a copy branch in both consumers AND verify
         * it is NOT in this set.
         *
         *  - CLIENT_REQUEST: the user just clicked cancel — a "your action
         *    was processed" mail is noise.
         *  - NATURAL_EXPIRY: the series finished as designed; no surprise to
         *    flag to the user.
         *  - SCHEDULE_CHANGED: handled per-booking by the reschedule flow,
         *    not at the series level.
         *
         * Before this constant existed (PR-14 → review fix), the policies were
         * coupled by comment + duplicated `else -> return` / `else -> null`
         * branches. Adding a new reason silently produced "no notification on
         * either channel" with no test signal — exactly the drift bug HIGH-1
         * called out. Now both sites consume this set explicitly and a
         * developer who introduces a new reason must make a deliberate choice
         * about whether to add it here.
         */
        val SUPPRESSED_REASONS: Set<SeriesCancellationReason> = setOf(
            CLIENT_REQUEST,
            NATURAL_EXPIRY,
            SCHEDULE_CHANGED,
            // A blocked client is not told the series stopped — a "series cancelled" mail would
            // both be noise and reveal the block (the enumeration concern). The master acted
            // deliberately; the client simply can't self-book/reschedule anymore.
            CLIENT_BLOCKED,
        )
    }
}
