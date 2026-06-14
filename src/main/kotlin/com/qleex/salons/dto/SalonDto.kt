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
    val avgRating: Double? = null,
    val reviewCount: Long = 0,
    val createdAt: Instant,
    // Location fields — populated from V15/V17 columns. `null` for salons
    // that haven't filled in their address yet. Access notes/accessNotes
    // only surfaced to owners + staff (anonymous projection drops them).
    val address: String? = null,
    val shortAddress: String? = null,
    val city: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val precisionLevel: String = "EXACT",
    val geoSource: String? = null,
    val geoUpdatedAt: Instant? = null,
    val landmark: String? = null,
    val fiasId: String? = null,
    val kladrId: String? = null,
    val confidence: Double? = null,
    val accessNotes: Map<String, Any?>? = null,
) {
    companion object {
        fun from(salon: Salon, masterCount: Int, avgRating: Double? = null, reviewCount: Long = 0) = SalonDto(
            id = salon.id!!,
            name = salon.name,
            logoUrl = salon.logoUrl,
            primaryColor = salon.primaryColor,
            description = salon.description,
            masterCount = masterCount,
            avgRating = avgRating,
            reviewCount = reviewCount,
            createdAt = salon.createdAt,
            address = salon.address,
            shortAddress = salon.shortAddress,
            city = salon.city,
            latitude = salon.latitude,
            longitude = salon.longitude,
            precisionLevel = salon.precisionLevel.name,
            geoSource = salon.geoSource?.name,
            geoUpdatedAt = salon.geoUpdatedAt,
            landmark = salon.landmark,
            fiasId = salon.fiasId,
            kladrId = salon.kladrId,
            confidence = salon.confidence,
            accessNotes = salon.accessNotes,
        )
    }
}
