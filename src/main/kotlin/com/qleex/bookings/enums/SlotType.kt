package com.qleex.bookings.enums

/**
 * «Тип слотов» — WHICH candidate starts the slot engine enumerates inside a working
 * window. Optional continuation of «шаг записи» (see
 * [com.qleex.bookings.SlotEngine.SlotSearchContext.slotStepMinutes]).
 *
 * The type changes ONLY the set of enumerated starts. Every other rule —
 * buffer, `minAdvanceMinutes`, `maxBookingsPerDay`, time blocks, recurring breaks,
 * vacation/exception resolution, the deposit-by-risk decision and the DB-level
 * anti-double-booking `EXCLUDE USING gist` — is applied to each candidate exactly
 * as before, whichever type is selected.
 *
 * Stored as TEXT + CHECK (`@Enumerated(EnumType.STRING)`), like every other enum
 * in this schema.
 */
enum class SlotType {
    /**
     * Even grid anchored on the start of each working window, stepped by
     * `slotStepMinutes`. The historical (and default) behaviour: byte-identical
     * to what the engine did before the type existed.
     */
    FIXED,

    /**
     * "Прилипание" — candidate starts are the window start plus the first legal
     * moment after each existing booking in that window (`booking.endsAt + buffer`).
     * A new appointment therefore lands flush against a neighbour instead of
     * carving an unusable gap out of the day.
     *
     * `slotStepMinutes` is deliberately NOT applied here: the anchors are real
     * appointment ends, which sit wherever the previous service happened to end,
     * so snapping them back onto an even grid would re-introduce exactly the gap
     * this type exists to remove.
     *
     * Degenerate case — a window with no bookings yet offers exactly one candidate,
     * the window start. It does NOT fall back to [FIXED]: a fallback would make the
     * day jump from "the whole grid" to "one start" the instant the first booking
     * lands, which is both surprising and the opposite of packing. Starting at the
     * top of the window and growing one anchor per booking is continuous and
     * monotone — the day fills back-to-back from its own beginning.
     */
    PACKED,
}
