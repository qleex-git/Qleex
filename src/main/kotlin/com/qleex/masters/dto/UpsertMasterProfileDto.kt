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
    @field:Size(max = 64) val fiasId: String? = null,
    @field:Size(max = 32) val kladrId: String? = null,
    // 0 = explicit "turn off at-home" (stored as NULL); 1..200 = radius. Null = field omitted.
    @field:Min(0) @field:Max(200) val serviceRadiusKm: Int? = null,
    @field:DecimalMin(value = "0.0") @field:DecimalMax(value = "1.0") val confidence: Double? = null,
    @field:Size(max = 100) val socialInstagram: String? = null,
    @field:Size(max = 100) val socialTiktok: String? = null,
    // V3 polish fields. The profile form always sends these, so empty string / empty
    // list = clear. Tag keys are validated against the server allowlist + count in
    // MasterProfileService; workingSince is clamped to ≤ current year there too.
    @field:Size(max = 100) val socialVk: String? = null,
    @field:Size(max = 100) val socialTelegram: String? = null,
    @field:Size(max = 500) val website: String? = null,
    @field:Min(1950) @field:Max(2100) val workingSince: Int? = null,
    @field:Size(max = 12) val tags: List<String>? = null,
    @field:Min(0) @field:Max(10080) val minAdvanceMinutes: Int? = null,
    @field:Min(1) @field:Max(365) val maxAdvanceDays: Int? = null,
    // feature #13 anti-burnout cap. 0 = explicit "no limit" (stored as NULL); 1..50 = daily cap.
    // Null = field omitted (preserve-on-omit, like serviceRadiusKm).
    @field:Min(0) @field:Max(50) val maxBookingsPerDay: Int? = null,
    val profileType: MasterProfileType? = null,
    /**
     * "Моего города нет в списке" — the master picked a real (DaData-verified) city
     * that isn't in [com.qleex.common.config.CityRegistry] yet. When true the service
     * skips registry resolution, stores `city` as typed with a NULL `cityId`, and
     * forces the profile to DRAFT so it stays off every public surface until the
     * city is launched (a cityId=null APPROVED profile would otherwise leak into the
     * catalog — visibility keys off moderationStatus, never cityId). Surfaced to
     * admins via the city-requests queue. `city` is still @NotBlank.
     */
    /**
     * Nullable on purpose: Boot 4 runs Jackson 3 (tools.jackson) and this project does NOT have the
     * Jackson-3 Kotlin module on the classpath, so Kotlin default parameter values are NOT applied
     * during deserialization — an omitted field arrives as `null`. For a non-null `Boolean` that is
     * an instant 500 ("Cannot map `null` into type `boolean`"), which is exactly what a client
     * sending only {displayName, city} hits. Read it via `isCityPending`, never directly.
     * See docs/plans/client-base-portability.md for the underlying module gap.
     */
    val cityPending: Boolean? = false,
) {
    /** Null (field omitted by the client) means "not pending" — see the property KDoc. */
    val isCityPending: Boolean get() = cityPending == true
}
