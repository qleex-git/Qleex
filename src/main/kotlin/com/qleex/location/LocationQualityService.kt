package com.qleex.location

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Composite quality score for a stored location. Zero-to-hundred summary
 * used by:
 *
 *   * `/master/profile` and `/salon/edit` — "Качество адреса 72/100",
 *     with per-suggestion nudges.
 *   * `/admin/location-quality` dashboard — list low-score profiles so
 *     staff can ask owners to improve.
 *
 * Weights (sum = 100):
 *   precision    30
 *   accessNotes  20
 *   recency      15
 *   source       15
 *   landmark     10
 *   confidence   10
 *
 * Derives `arrivalReadiness` and `listingConsistency` so every location
 * snapshot has one consolidated quality object.
 */
@Service
class LocationQualityService(
    private val clock: Clock,
    private val arrivalReadinessService: ArrivalReadinessService,
    private val listingConsistencyService: ListingConsistencyService,
) {
    fun score(snapshot: LocationSnapshot): LocationQualityScore {
        val breakdown = LocationQualityBreakdown(
            precision = scorePrecision(snapshot.precisionLevel),
            source = scoreSource(snapshot.geoSource),
            recency = scoreRecency(snapshot.geoUpdatedAt),
            accessNotes = scoreAccessNotes(snapshot.accessNotes),
            landmark = if (!snapshot.landmark.isNullOrBlank()) 10 else 0,
            confidence = scoreConfidence(snapshot.confidence),
        )
        val arrival = arrivalReadinessService.compute(snapshot)
        val listing = if (snapshot.displayName != null) {
            listingConsistencyService.compute(snapshot)
        } else {
            null
        }
        return LocationQualityScore(
            score = breakdown.total,
            breakdown = breakdown,
            arrivalReadiness = arrival,
            listingConsistency = listing,
            suggestions = buildSuggestions(snapshot, breakdown),
        )
    }

    private fun scorePrecision(precision: PrecisionLevel): Int = when (precision) {
        PrecisionLevel.EXACT -> 30
        PrecisionLevel.GENERALIZED -> 18
        PrecisionLevel.AREA -> 8
        PrecisionLevel.NONE -> 0
    }

    private fun scoreSource(source: GeoSource?): Int = when (source) {
        GeoSource.GEOCODER -> 15
        GeoSource.IMPORT -> 12
        GeoSource.BROWSER -> 10
        GeoSource.MANUAL -> 6
        null -> 0
    }

    private fun scoreRecency(updatedAt: Instant?): Int {
        if (updatedAt == null) return 0
        val days = Duration.between(updatedAt, Instant.now(clock)).toDays()
        return when {
            days < 30 -> 15
            days < 90 -> 12
            days < 180 -> 8
            days < 365 -> 4
            else -> 0
        }
    }

    private fun scoreAccessNotes(notes: Map<String, Any?>?): Int {
        if (notes.isNullOrEmpty()) return 0
        val weighted = listOf(
            "entrance" to 8,
            "apartment" to 4,
            "floor" to 3,
            "intercom" to 3,
            "parking" to 1,
            "comment" to 1,
        )
        return weighted.sumOf { (key, weight) ->
            if (!notes[key]?.toString().isNullOrBlank()) weight else 0
        }.coerceAtMost(20)
    }

    private fun scoreConfidence(confidence: Double?): Int {
        if (confidence == null) return 0
        return (confidence * 10).toInt().coerceIn(0, 10)
    }

    private fun buildSuggestions(
        snapshot: LocationSnapshot,
        breakdown: LocationQualityBreakdown,
    ): List<QualitySuggestion> {
        val out = mutableListOf<QualitySuggestion>()

        if (snapshot.accessNotes?.get("entrance")?.toString().isNullOrBlank()) {
            out += QualitySuggestion(
                code = QualitySuggestionCode.ADD_ENTRANCE,
                message = "Добавьте подъезд / вход — клиенты не будут путаться",
                scoreImpact = 8,
            )
        }

        if ((snapshot.confidence ?: 0.0) < 0.7) {
            out += QualitySuggestion(
                code = QualitySuggestionCode.VERIFY_COORDS,
                message = "Проверьте, что пин указывает на нужное здание",
                scoreImpact = 10,
            )
        }

        val staleDays = snapshot.geoUpdatedAt?.let {
            Duration.between(it, Instant.now(clock)).toDays()
        }
        if (staleDays != null && staleDays > 180) {
            out += QualitySuggestion(
                code = QualitySuggestionCode.UPDATE_STALE,
                message = "Адрес давно не обновлялся, подтвердите местоположение",
                scoreImpact = 8,
            )
        }

        if (snapshot.landmark.isNullOrBlank()) {
            out += QualitySuggestion(
                code = QualitySuggestionCode.ADD_LANDMARK,
                message = "Добавьте ориентир (метро / район)",
                scoreImpact = 10,
            )
        }

        if (snapshot.geoSource != GeoSource.GEOCODER && !snapshot.address.isNullOrBlank()) {
            out += QualitySuggestion(
                code = QualitySuggestionCode.NORMALIZE_DADATA,
                message = "Выберите адрес из подсказок DaData — это нужно для листингов на картах",
                scoreImpact = 15,
            )
        }

        return out
    }
}
