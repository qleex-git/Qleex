package com.qleex.location

import com.qleex.masters.enums.PrecisionLevel
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Classifies a location's readiness for a client visit into one of five
 * buckets (see [ArrivalReadiness]). Pure function — no DB access, no I/O.
 *
 * Rules (first match wins):
 *   1. PRIVACY_HIDDEN — viewer sees GENERALIZED projection (anon on a
 *      private master, or CANCELLED booking).
 *   2. LOW_CONFIDENCE — reverse-geocoder confidence < 0.7.
 *   3. STALE — geo_updated_at older than 180 days.
 *   4. READY — EXACT + entrance in accessNotes + confidence ≥ 0.8 + fresh
 *      (< 90 days).
 *   5. NEEDS_DETAILS — everything else (EXACT but accessNotes incomplete).
 *
 * The ordering keeps the "most actionable" label on top: privacy is
 * non-negotiable first, then reliability signals (confidence / freshness),
 * then the completeness nudge last.
 */
@Service
class ArrivalReadinessService(
    private val clock: Clock,
) {
    fun compute(snapshot: LocationSnapshot): ArrivalReadiness {
        val hiddenByPrivacy = snapshot.precisionLevel != PrecisionLevel.EXACT &&
            !snapshot.viewerIsOwnerOrStaff
        if (hiddenByPrivacy) return ArrivalReadiness.PRIVACY_HIDDEN

        val confidence = snapshot.confidence
        if (confidence != null && confidence < 0.7) return ArrivalReadiness.LOW_CONFIDENCE

        val age = ageInDays(snapshot.geoUpdatedAt)
        if (age != null && age > 180) return ArrivalReadiness.STALE

        val hasEntrance = !snapshot.accessNotes?.get("entrance")?.toString().isNullOrBlank()
        val confidenceOk = confidence == null || confidence >= 0.8
        val fresh = age == null || age < 90

        return if (snapshot.precisionLevel == PrecisionLevel.EXACT && hasEntrance && confidenceOk && fresh) {
            ArrivalReadiness.READY
        } else {
            ArrivalReadiness.NEEDS_DETAILS
        }
    }

    private fun ageInDays(updatedAt: Instant?): Long? {
        if (updatedAt == null) return null
        return Duration.between(updatedAt, Instant.now(clock)).toDays()
    }
}
