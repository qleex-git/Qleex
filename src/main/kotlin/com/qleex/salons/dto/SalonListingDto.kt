package com.qleex.salons.dto

import java.time.Instant
import java.util.UUID

data class SalonListingDto(
    val id: UUID,
    val name: String,
    val logoUrl: String?,
    val city: String?,
    val masterCount: Int,
    val avgRating: Double? = null,
    val reviewCount: Long = 0,
    val topServices: List<String> = emptyList(),
    val createdAt: Instant,
)
