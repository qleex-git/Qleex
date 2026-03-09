package com.qleex.masters.dto

import java.time.Instant

data class MasterTrustDto(
    val completedBookings: Long,
    val memberSince: Instant,
    val hasVerifiedPhone: Boolean,
)
