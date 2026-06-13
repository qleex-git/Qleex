package com.qleex.reviews.dto

/**
 * Outcome of a master-initiated "request a review" action.
 * - SENT   — the Telegram prompt was delivered to the client now.
 * - QUEUED — the client is in quiet hours; the existing review-request scheduler will
 *            deliver it automatically once the quiet window passes (the booking is left
 *            unmarked, so it stays selectable by [ReviewRequestScheduler]).
 */
data class ReviewRequestResultDto(
    val status: String,
    val message: String,
)
