package com.qleex.bookings.dto

import java.time.Instant

data class SlotDto(
    val startsAt: Instant,
    val endsAt: Instant,
    // Smart-recommendation fit score (lower = packs tighter against existing bookings;
    // see SlotScoring.computeGapScore). Nullable so non-engine constructions stay valid;
    // populated by SlotEngine.findSlotsForDay.
    val gapScore: Int? = null,
    val recommendationReason: String? = null,
)
