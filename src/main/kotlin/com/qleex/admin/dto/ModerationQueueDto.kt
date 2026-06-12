package com.qleex.admin.dto

import java.time.Instant

/** Moderation backlog counts + oldest-pending age for the admin moderation overview. */
data class ModerationQueueDto(
    val portfolioPending: Long,
    val portfolioRejected: Long,
    val portfolioOldestPendingAt: Instant?,
    val reviewsPending: Long,
    val reviewsOldestPendingAt: Instant?,
    val abuseReportsOpen: Long,
)
