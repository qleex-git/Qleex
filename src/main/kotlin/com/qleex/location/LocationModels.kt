package com.qleex.location

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import java.time.Instant

/**
 * Shared data classes for derived location states (ArrivalReadiness,
 * LocationQualityScore, ListingConsistency). Kept entity-agnostic so the
 * same services can score a MasterProfile, a Salon, or a UserSavedAddress
 * without leaking entity types into the `com.qleex.location` package.
 */

data class LocationSnapshot(
    val address: String?,
    val shortAddress: String?,
    val landmark: String?,
    val city: String?,
    val latitude: Double?,
    val longitude: Double?,
    val precisionLevel: PrecisionLevel,
    val geoSource: GeoSource?,
    val geoUpdatedAt: Instant?,
    val confidence: Double?,
    val accessNotes: Map<String, Any?>?,
    val displayName: String? = null, // salon name / master display_name
    val phone: String? = null, // for listing consistency
    val hasHours: Boolean = false, // for listing consistency
    val isPubliclyVisible: Boolean = true,
    val viewerIsOwnerOrStaff: Boolean = false,
)

/**
 * Derived operational state. Drives badge rendering everywhere an address
 * appears: master profile, salon page, booking detail, admin dashboard.
 */
enum class ArrivalReadiness {
    /** EXACT + accessNotes.entrance set + confidence ≥0.8 + fresh (<90d). */
    READY,

    /** EXACT but accessNotes incomplete — nudge owner to add подъезд/этаж. */
    NEEDS_DETAILS,

    /** Pin exists but reverse-geocoder confidence <0.7 — verify on map. */
    LOW_CONFIDENCE,

    /** Pin hasn't been touched in >180d — recheck. */
    STALE,

    /**
     * Anonymous viewer on a GENERALIZED master: exact address and access
     * notes are hidden until the booking is CONFIRMED. The label stays so
     * the UI can show "Адрес после подтверждения".
     */
    PRIVACY_HIDDEN,
}

enum class ListingIssue {
    NAME_UNCANONICAL,    // display name has unnecessary prefixes or symbols
    ADDRESS_NON_DADATA,  // address not normalized via DaData
    NO_LANDMARK,
    NO_ENTRANCE,         // accessNotes.entrance missing
    NO_PHONE,            // blocks Yandex Maps listing
    NO_HOURS,
    COORDINATES_STALE,   // geoUpdatedAt >365d
}

data class ListingConsistency(
    val score: Int, // 0..100
    val issues: List<ListingIssue>,
)

enum class QualitySuggestionCode {
    ADD_ENTRANCE,
    VERIFY_COORDS,
    UPDATE_STALE,
    ADD_LANDMARK,
    NORMALIZE_DADATA,
}

data class QualitySuggestion(
    val code: QualitySuggestionCode,
    val message: String,
    val scoreImpact: Int,
)

data class LocationQualityBreakdown(
    val precision: Int, // 0..30
    val source: Int, // 0..15
    val recency: Int, // 0..15
    val accessNotes: Int, // 0..20
    val landmark: Int, // 0..10
    val confidence: Int,      // 0..10
) {
    val total: Int get() = precision + source + recency + accessNotes + landmark + confidence
}

data class LocationQualityScore(
    val score: Int, // 0..100
    val breakdown: LocationQualityBreakdown,
    val arrivalReadiness: ArrivalReadiness,
    val listingConsistency: ListingConsistency?,
    val suggestions: List<QualitySuggestion>,
)

/**
 * Result of geocoding a free-text address via DaData suggest/address.
 * [precisionLevel] is mapped conservatively from DaData `qc_geo` and is never
 * overstated — a city-centroid match (`qc_geo` 3/4) yields AREA, which the
 * caller's `deriveAddressVerification` then routes to the admin review queue
 * rather than auto-trusting as an exact pin.
 */
data class GeocodeResult(
    val latitude: Double,
    val longitude: Double,
    val precisionLevel: PrecisionLevel,
    val fiasId: String?,
    val kladrId: String?,
    /** 0.0..1.0, derived from qc_geo — feeds MasterProfile.confidence. */
    val confidence: Double?,
)
