package com.qleex.users.dto

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.users.entity.UserSavedAddress
import com.qleex.users.enums.SavedAddressLabel
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class SavedAddressDto(
    val id: UUID,
    val label: SavedAddressLabel,
    val title: String?,
    val address: String,
    val shortAddress: String?,
    val latitude: Double,
    val longitude: Double,
    val precisionLevel: PrecisionLevel,
    val accessNotes: Map<String, Any?>?,
    val landmark: String?,
    val fiasId: String?,
    val kladrId: String?,
    val confidence: Double?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(e: UserSavedAddress) = SavedAddressDto(
            id = e.id!!,
            label = e.label,
            title = e.title,
            address = e.address,
            shortAddress = e.shortAddress,
            latitude = e.latitude,
            longitude = e.longitude,
            precisionLevel = e.precisionLevel,
            accessNotes = e.accessNotes,
            landmark = e.landmark,
            fiasId = e.fiasId,
            kladrId = e.kladrId,
            confidence = e.confidence,
            createdAt = e.createdAt,
            updatedAt = e.updatedAt,
        )
    }
}

/**
 * Write-side payload. `label` is required; HOME/WORK enforce single-row
 * uniqueness at the DB level, so creating a second HOME triggers a
 * business-rule exception with the existing id for UI to disambiguate.
 *
 * Coordinates are non-null (saved addresses always require a pin); range
 * validated via @DecimalMin/Max so invalid inputs get a 400 at the boundary
 * instead of a 500 via IllegalArgumentException downstream.
 *
 * accessNotes is Map<String, Any?>? to match the JSONB column and entity —
 * DaData suggestions can carry numeric fields (floor, apartment number) so
 * coercing to String at DTO-edge would lose type fidelity.
 */
data class UpsertSavedAddressDto(
    @field:NotNull val label: SavedAddressLabel,
    @field:Size(max = 100) val title: String? = null,
    @field:NotBlank @field:Size(max = 500) val address: String,
    @field:Size(max = 200) val shortAddress: String? = null,
    @field:NotNull
    @field:DecimalMin(value = "-90.0", message = "latitude должна быть от -90 до 90")
    @field:DecimalMax(value = "90.0", message = "latitude должна быть от -90 до 90")
    val latitude: Double,
    @field:NotNull
    @field:DecimalMin(value = "-180.0", message = "longitude должна быть от -180 до 180")
    @field:DecimalMax(value = "180.0", message = "longitude должна быть от -180 до 180")
    val longitude: Double,
    val precisionLevel: PrecisionLevel? = null,
    val geoSource: GeoSource? = null,
    val accessNotes: Map<String, Any?>? = null,
    @field:Size(max = 500) val landmark: String? = null,
    @field:Size(max = 64) val fiasId: String? = null,
    @field:Size(max = 32) val kladrId: String? = null,
    @field:DecimalMin(value = "0.0") @field:DecimalMax(value = "1.0")
    val confidence: Double? = null,
)
