package com.qleex.masters.dto

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.enums.TimeOfDay
import java.time.Clock
import java.time.LocalDate
import java.util.EnumSet
import java.util.UUID

data class MasterCatalogFilters(
    val city: String? = null,
    val salonId: UUID? = null,
    val q: String? = null,
    val sort: MasterSort = MasterSort.DEFAULT,
    val category: ServiceCategory? = null,
    val specialization: String? = null,
    // *Kopecks fields are Long-everywhere per project convention.
    // API surface still accepts Int rubles (caller-side), then multiplies
    // ×100 to kopecks here in the factory; the multiplied value can
    // exceed Int.MAX_VALUE (~21 475 RUB), so the persisted form is Long.
    val priceMinKopecks: Long? = null,
    val priceMaxKopecks: Long? = null,
    val minRating: Double? = null,
    val availableToday: Boolean = false,
    val today: LocalDate? = null,
    val todayDow: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusKm: Int? = null,
    val bbox: BoundingBox? = null,
    // Moscow-market district / metro filter. Matches masters whose point falls
    // within the named landmark's radius (spatial EXISTS over public.landmarks,
    // reusing the existing seed data — no master-side column). Currently only
    // Moscow landmarks are seeded, so these are effectively Moscow-only today.
    val district: String? = null,
    val metro: String? = null,
    // Slot-accurate availability filter (GET /public/masters/availability).
    // When [availableDate] is set the catalog returns only masters with a real
    // free slot on that date, optionally narrowed to [timesOfDay] windows.
    val availableDate: LocalDate? = null,
    val timesOfDay: EnumSet<TimeOfDay> = EnumSet.noneOf(TimeOfDay::class.java),
    // Explicit opt-in for the avito-style tiered ranking (home-page popular
    // service chips). Effective only with BOTH q and category present —
    // see MasterCatalogService.searchProjections.
    val tiered: Boolean = false,
) {
    companion object {
        fun from(
            city: String?,
            salonId: UUID?,
            q: String?,
            sort: MasterSort,
            category: ServiceCategory?,
            priceMin: Int?,
            priceMax: Int?,
            minRating: Double?,
            availableToday: Boolean?,
            clock: Clock,
            latitude: Double? = null,
            longitude: Double? = null,
            radiusKm: Int? = null,
            bbox: BoundingBox? = null,
            availableDate: LocalDate? = null,
            timesOfDay: EnumSet<TimeOfDay> = EnumSet.noneOf(TimeOfDay::class.java),
            specialization: String? = null,
            tiered: Boolean = false,
            district: String? = null,
            metro: String? = null,
        ): MasterCatalogFilters {
            if (priceMin != null && priceMin < 0)
                throw BusinessRuleException("priceMin must be >= 0")
            if (priceMax != null && priceMax < 0)
                throw BusinessRuleException("priceMax must be >= 0")
            if (priceMin != null && priceMax != null && priceMin > priceMax)
                throw BusinessRuleException("priceMin must be <= priceMax")
            if (minRating != null && (minRating < 0 || minRating > 5))
                throw BusinessRuleException("minRating must be between 0 and 5")

            // Geo validation
            if ((latitude == null) != (longitude == null))
                throw BusinessRuleException("latitude and longitude must be both set or both null")
            if (latitude != null && (latitude < -90.0 || latitude > 90.0))
                throw BusinessRuleException("latitude must be between -90 and 90")
            if (longitude != null && (longitude < -180.0 || longitude > 180.0))
                throw BusinessRuleException("longitude must be between -180 and 180")
            if (radiusKm != null && (radiusKm < 1 || radiusKm > 100))
                throw BusinessRuleException("radiusKm must be between 1 and 100")

            // DISTANCE sort without coordinates → fallback to DEFAULT.
            // EARLIEST_AVAILABLE without a date → fallback to DEFAULT (the slot
            // ranking is meaningless with no target date).
            val effectiveSort = when {
                sort == MasterSort.DISTANCE && latitude == null -> MasterSort.DEFAULT
                sort == MasterSort.EARLIEST_AVAILABLE && availableDate == null -> MasterSort.DEFAULT
                else -> sort
            }

            val isAvailableToday = availableToday == true
            val today = if (isAvailableToday) LocalDate.now(clock) else null
            val todayDow = today?.dayOfWeek?.name

            bbox?.validate()

            return MasterCatalogFilters(
                city = city,
                salonId = salonId,
                q = q?.trim()?.takeIf { it.isNotBlank() },
                sort = effectiveSort,
                category = category,
                // toLong() before ×100 — Int overflow at ~21 475 000 kopecks (≈ 215 000 RUB filter ceiling).
                priceMinKopecks = priceMin?.toLong()?.times(100L),
                priceMaxKopecks = priceMax?.toLong()?.times(100L),
                minRating = minRating,
                availableToday = isAvailableToday,
                today = today,
                todayDow = todayDow,
                latitude = latitude,
                longitude = longitude,
                radiusKm = radiusKm,
                bbox = bbox,
                availableDate = availableDate,
                timesOfDay = timesOfDay,
                specialization = specialization?.trim()?.takeIf { it.isNotBlank() },
                tiered = tiered,
                district = district?.trim()?.takeIf { it.isNotBlank() },
                metro = metro?.trim()?.takeIf { it.isNotBlank() },
            )
        }
    }
}

/**
 * Viewport bounding box for map-mode catalog search. Composes AND with the
 * radius filter when both are present — clients usually send one, but we
 * keep the operator as AND so the narrower filter always wins.
 *
 * Parsed from a comma-separated `?bbox=minLat,minLng,maxLat,maxLng` query
 * parameter by the controller.
 */
data class BoundingBox(
    val minLat: Double,
    val minLng: Double,
    val maxLat: Double,
    val maxLng: Double,
) {
    fun validate() {
        if (minLat !in -90.0..90.0 || maxLat !in -90.0..90.0)
            throw BusinessRuleException("bbox latitude must be between -90 and 90")
        if (minLng !in -180.0..180.0 || maxLng !in -180.0..180.0)
            throw BusinessRuleException("bbox longitude must be between -180 and 180")
        if (minLat >= maxLat)
            throw BusinessRuleException("bbox minLat must be less than maxLat")
        if (minLng >= maxLng)
            throw BusinessRuleException("bbox minLng must be less than maxLng")
        // Cap the viewport area to prevent the catalog from being abused as
        // a "list every master in the country" endpoint. ~10° × 10° covers
        // Moscow + the entire Central Federal District comfortably.
        if (maxLat - minLat > 10.0 || maxLng - minLng > 10.0)
            throw BusinessRuleException("bbox too large (max 10 degrees per axis)")
    }

    companion object {
        /** Parse `minLat,minLng,maxLat,maxLng`. Returns null on blank input. */
        fun parse(raw: String?): BoundingBox? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(",").map { it.trim() }
            if (parts.size != 4)
                throw BusinessRuleException("bbox must be 'minLat,minLng,maxLat,maxLng'")
            val nums = try {
                parts.map { it.toDouble() }
            } catch (_: NumberFormatException) {
                throw BusinessRuleException("bbox coordinates must be numbers")
            }
            return BoundingBox(nums[0], nums[1], nums[2], nums[3]).also { it.validate() }
        }
    }
}
