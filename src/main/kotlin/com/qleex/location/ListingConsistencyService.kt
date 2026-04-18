package com.qleex.location

import com.qleex.masters.enums.GeoSource
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Scores how "external-map ready" a salon or public master profile is.
 *
 * Russian beauty clients discover much of their supply through Yandex Maps,
 * 2GIS, and Google Maps listings (DIKIDI funnel pattern). Before Qleex can
 * ship a salon to those channels it must have:
 *
 *   * a canonical display name (no noise prefixes like "ИП Иванов")
 *   * a DaData-normalized address
 *   * a landmark for low-confidence fallback
 *   * an entrance hint for client arrival
 *   * a phone number (Yandex Maps requires one)
 *   * working hours
 *   * coordinates refreshed in the past year
 *
 * Each failing check drops the score in proportion to its weight (total
 * 100 → perfect). Issues are returned as a typed list so the UI can link
 * each one directly to the offending field on salon edit.
 */
@Service
class ListingConsistencyService(
    private val clock: Clock,
) {
    fun compute(snapshot: LocationSnapshot): ListingConsistency {
        val issues = mutableListOf<ListingIssue>()
        var score = 100

        if (isNameUncanonical(snapshot.displayName)) {
            issues += ListingIssue.NAME_UNCANONICAL
            score -= 10
        }

        if (snapshot.geoSource != GeoSource.GEOCODER && !snapshot.address.isNullOrBlank()) {
            // Non-GEOCODER means the row was entered/imported manually and
            // we can't claim the address is DaData-normalized.
            issues += ListingIssue.ADDRESS_NON_DADATA
            score -= 15
        }

        if (snapshot.landmark.isNullOrBlank()) {
            issues += ListingIssue.NO_LANDMARK
            score -= 10
        }

        if (snapshot.accessNotes?.get("entrance")?.toString().isNullOrBlank()) {
            issues += ListingIssue.NO_ENTRANCE
            score -= 15
        }

        if (snapshot.phone.isNullOrBlank()) {
            issues += ListingIssue.NO_PHONE
            score -= 25 // biggest single drop — Yandex Maps blocks listings without a phone
        }

        if (!snapshot.hasHours) {
            issues += ListingIssue.NO_HOURS
            score -= 15
        }

        if (isStale(snapshot.geoUpdatedAt)) {
            issues += ListingIssue.COORDINATES_STALE
            score -= 10
        }

        return ListingConsistency(score = score.coerceIn(0, 100), issues = issues.toList())
    }

    private fun isNameUncanonical(name: String?): Boolean {
        if (name.isNullOrBlank()) return true
        // Common noise prefixes / symbols Russian marketplace listings flag
        // on admin review: legal-form prefixes, trailing quotes, emoji.
        val normalized = name.trim()
        if (normalized != normalized.trim('"', '\'', '«', '»', '(', ')')) return true
        return NOISE_PREFIXES.any { normalized.startsWith(it, ignoreCase = true) }
    }

    private fun isStale(updatedAt: Instant?): Boolean {
        if (updatedAt == null) return true
        return Duration.between(updatedAt, Instant.now(clock)).toDays() > 365
    }

    companion object {
        private val NOISE_PREFIXES = listOf("ИП ", "ООО ", "АО ", "ЗАО ", "ПАО ")
    }
}
