package com.qleex.salons.dto

import com.qleex.salons.repository.SalonSearchProjection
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
    // Location fields — Phase 3 exposure. `null` when salon has no address yet.
    val address: String? = null,
    val shortAddress: String? = null,
    val landmark: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val precisionLevel: String = "EXACT",
    val distanceKm: Double? = null,
) {
    companion object {
        fun from(projection: SalonSearchProjection): SalonListingDto =
            SalonListingDto(
                id = projection.getId(),
                name = projection.getName(),
                logoUrl = projection.getLogoUrl(),
                city = projection.getCity(),
                masterCount = projection.getMasterCount(),
                avgRating = projection.getAvgRating(),
                reviewCount = projection.getReviewCount(),
                topServices = emptyList(), // filled in by SalonCatalogService when needed
                createdAt = projection.getCreatedAt(),
                address = projection.getAddress(),
                shortAddress = projection.getShortAddress(),
                landmark = projection.getLandmark(),
                latitude = projection.getLatitude(),
                longitude = projection.getLongitude(),
                precisionLevel = projection.getPrecisionLevel(),
                distanceKm = metersToKm(projection.getDistanceMeters()),
            )

        private fun metersToKm(meters: Double?): Double? {
            if (meters == null) return null
            return Math.round(meters / 100.0) / 10.0
        }
    }
}
