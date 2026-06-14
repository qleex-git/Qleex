package com.qleex.salons.dto

import com.qleex.common.validation.ValidPublicUrl
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Size

/**
 * Partial-update payload for `PUT /api/v1/app/salons/me`.
 *
 * All fields optional — only non-null fields are applied. Geo fields are
 * validated via `GeoFieldValidator` in the service layer. Coordinates
 * must be present as a pair (both or neither); address is required when
 * coordinates are present.
 *
 * Salons default to `precisionLevel = EXACT` because they are public
 * businesses — owners can override but the UI only surfaces this when
 * the salon is a private studio without a street address.
 */
data class UpdateSalonDto(
    val name: String? = null,
    @field:Size(max = 2048) @field:ValidPublicUrl
    val logoUrl: String? = null,
    val primaryColor: String? = null,
    val description: String? = null,
    @field:Size(max = 500) val address: String? = null,
    @field:Size(max = 200) val shortAddress: String? = null,
    @field:Size(max = 100) val city: String? = null,
    @field:DecimalMin(value = "-90.0") @field:DecimalMax(value = "90.0")
    val latitude: Double? = null,
    @field:DecimalMin(value = "-180.0") @field:DecimalMax(value = "180.0")
    val longitude: Double? = null,
    val precisionLevel: PrecisionLevel? = null,
    val geoSource: GeoSource? = null,
    val accessNotes: Map<String, Any?>? = null,
    @field:Size(max = 500) val landmark: String? = null,
    @field:Size(max = 64) val fiasId: String? = null,
    @field:Size(max = 32) val kladrId: String? = null,
    @field:DecimalMin(value = "0.0") @field:DecimalMax(value = "1.0")
    val confidence: Double? = null,
)
