package com.qleex.masters.dto

import com.qleex.common.validation.ValidPublicUrl
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.MasterProfileType
import com.qleex.masters.enums.PrecisionLevel
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class UpsertMasterProfileDto(
    @field:NotBlank @field:Size(max = 100) val displayName: String,
    @field:Size(max = 2048) @field:ValidPublicUrl val avatarUrl: String? = null,
    @field:Size(max = 2000) val bio: String? = null,
    val cityId: String? = null,
    @field:NotBlank @field:Size(max = 100) val city: String,
    @field:Min(0) @field:Max(168) val cancellationWindowHours: Int? = null,
    @field:Size(max = 50) val timezone: String? = null,
    @field:Min(0) @field:Max(120) val bufferMinutes: Int? = null,
    @field:Size(max = 500) val address: String? = null,
    @field:Size(max = 200) val shortAddress: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val geoSource: GeoSource? = null,
    val precisionLevel: PrecisionLevel? = null,
    /**
     * Access notes bag — entrance / floor / apartment / intercom / parkingHint / comment.
     * Each value ≤ 200 chars; enforced in service validation (can't express via
     * nested jakarta annotations on Map).
     */
    val accessNotes: Map<String, String>? = null,
    @field:Size(max = 500) val landmark: String? = null,
    @field:DecimalMin(value = "0.0") @field:DecimalMax(value = "1.0") val confidence: Double? = null,
    @field:Size(max = 100) val socialInstagram: String? = null,
    @field:Size(max = 100) val socialTiktok: String? = null,
    @field:Min(0) @field:Max(10080) val minAdvanceMinutes: Int? = null,
    @field:Min(1) @field:Max(365) val maxAdvanceDays: Int? = null,
    val profileType: MasterProfileType? = null,
)
