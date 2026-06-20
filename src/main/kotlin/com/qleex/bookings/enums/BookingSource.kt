package com.qleex.bookings.enums

/**
 * Channel a booking originated from (attribution). DIRECT is the default when the client
 * starts from a master profile or the FE omits a source.
 */
enum class BookingSource {
    DIRECT,
    SEARCH,
    FAVORITE,

    /**
     * Replacement booking created by a reschedule. Deliberately measures "initiated as a
     * reschedule" rather than the original acquisition channel (which is discarded) — see
     * RescheduleCommandService.
     */
    REBOOK,
    GIFT_CARD,
    RECURRING,

    /** Created via the salon quick-add UI (salon owner books for a client). */
    SALON,

    /** Client arrived via a link the master shared (`/m/{slug}?source=shared`). Lets a master see
     *  how many bookings their own shared link drove — the share-loop growth metric. */
    SHARED,

    /** Master logged a walk-in client (physically present, no online booking) via solo quick-add. */
    WALK_IN,
}
