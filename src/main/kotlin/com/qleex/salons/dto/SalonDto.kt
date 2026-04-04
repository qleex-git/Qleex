package com.qleex.salons.dto

import com.qleex.salons.entity.Salon
import java.time.Instant
import java.util.UUID

data class SalonDto(
    val id: UUID,
    val name: String,
    val logoUrl: String?,
    val primaryColor: String,
    val description: String?,
    val masterCount: Int,
    val createdAt: Instant,
) {
    companion object {
        fun from(salon: Salon, masterCount: Int) = SalonDto(
            id = salon.id!!,
            name = salon.name,
            logoUrl = salon.logoUrl,
            primaryColor = salon.primaryColor,
            description = salon.description,
            masterCount = masterCount,
            createdAt = salon.createdAt,
        )
    }
}
