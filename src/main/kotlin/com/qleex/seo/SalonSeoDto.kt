package com.qleex.seo

import java.util.UUID

data class SalonSeoDto(
    val id: UUID,
    val name: String,
    val description: String?,
    val logoUrl: String?,
    val city: String?,
    val avgRating: Double?,
    val reviewCount: Long,
    val masterCount: Int,
    val isActive: Boolean,
)
