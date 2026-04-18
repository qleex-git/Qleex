package com.qleex.location

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class LocationQualityServiceTest {

    private val now = Instant.parse("2026-04-18T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val arrival = ArrivalReadinessService(clock)
    private val listing = ListingConsistencyService(clock)
    private val service = LocationQualityService(clock, arrival, listing)

    private fun pristine() = LocationSnapshot(
        address = "Москва, Тверская 7",
        shortAddress = "Тверская 7",
        landmark = "Рядом с м. Тверская",
        city = "Moscow",
        latitude = 55.7650,
        longitude = 37.6050,
        precisionLevel = PrecisionLevel.EXACT,
        geoSource = GeoSource.GEOCODER,
        geoUpdatedAt = now,
        confidence = 1.0,
        accessNotes = mapOf(
            "entrance" to "3",
            "apartment" to "45",
            "floor" to "5",
            "intercom" to "4521",
            "parking" to "во дворе",
            "comment" to "вход со двора",
        ),
    )

    @Test
    fun `pristine location scores 100`() {
        val result = service.score(pristine())
        assertEquals(100, result.score)
        assertEquals(100, result.breakdown.total)
    }

    @Test
    fun `GENERALIZED precision drops score compared to EXACT`() {
        val exact = service.score(pristine()).score
        val gen = service.score(pristine().copy(precisionLevel = PrecisionLevel.GENERALIZED)).score
        assertTrue(gen < exact)
    }

    @Test
    fun `stale recency is worth zero`() {
        val result = service.score(
            pristine().copy(geoUpdatedAt = now.minus(Duration.ofDays(400))),
        )
        assertEquals(0, result.breakdown.recency)
    }

    @Test
    fun `MANUAL geoSource worth less than GEOCODER`() {
        val manual = service.score(pristine().copy(geoSource = GeoSource.MANUAL)).breakdown.source
        val geo = service.score(pristine()).breakdown.source
        assertTrue(manual < geo)
    }

    @Test
    fun `empty accessNotes worth zero`() {
        val result = service.score(pristine().copy(accessNotes = null))
        assertEquals(0, result.breakdown.accessNotes)
    }

    @Test
    fun `entrance-only accessNotes contribute partial score`() {
        val result = service.score(pristine().copy(accessNotes = mapOf("entrance" to "3")))
        // entrance weighted 8, no other fields = 8
        assertEquals(8, result.breakdown.accessNotes)
    }

    @Test
    fun `accessNotes score caps at 20`() {
        val heavy = (1..20).associate { "field$it" to "value" } +
            mapOf("entrance" to "3", "apartment" to "45", "floor" to "5",
                  "intercom" to "123", "parking" to "p", "comment" to "c")
        val result = service.score(pristine().copy(accessNotes = heavy))
        assertTrue(result.breakdown.accessNotes <= 20)
    }

    @Test
    fun `null confidence contributes zero without crashing`() {
        val result = service.score(pristine().copy(confidence = null))
        assertEquals(0, result.breakdown.confidence)
    }

    @Test
    fun `no landmark flags suggestion ADD_LANDMARK`() {
        val result = service.score(pristine().copy(landmark = null))
        assertTrue(result.suggestions.any { it.code == QualitySuggestionCode.ADD_LANDMARK })
    }

    @Test
    fun `no entrance flags suggestion ADD_ENTRANCE`() {
        val result = service.score(pristine().copy(accessNotes = null))
        assertTrue(result.suggestions.any { it.code == QualitySuggestionCode.ADD_ENTRANCE })
    }

    @Test
    fun `low confidence flags VERIFY_COORDS`() {
        val result = service.score(pristine().copy(confidence = 0.4))
        assertTrue(result.suggestions.any { it.code == QualitySuggestionCode.VERIFY_COORDS })
    }

    @Test
    fun `stale geo flags UPDATE_STALE`() {
        val result = service.score(
            pristine().copy(geoUpdatedAt = now.minus(Duration.ofDays(200))),
        )
        assertTrue(result.suggestions.any { it.code == QualitySuggestionCode.UPDATE_STALE })
    }

    @Test
    fun `MANUAL source flags NORMALIZE_DADATA`() {
        val result = service.score(pristine().copy(geoSource = GeoSource.MANUAL))
        assertTrue(result.suggestions.any { it.code == QualitySuggestionCode.NORMALIZE_DADATA })
    }

    @Test
    fun `listingConsistency is null when displayName not provided`() {
        // Masters without salon / studios don't get a listing grade —
        // only salons (who plan to appear on Yandex / 2GIS / Google) do.
        val result = service.score(pristine().copy(displayName = null))
        assertNull(result.listingConsistency)
    }

    @Test
    fun `listingConsistency is populated when displayName set`() {
        val result = service.score(
            pristine().copy(
                displayName = "Rose",
                phone = "+7 495 123 45 67",
                hasHours = true,
            ),
        )
        assertNotNull(result.listingConsistency)
    }

    @Test
    fun `arrivalReadiness is propagated from ArrivalReadinessService`() {
        val result = service.score(pristine())
        assertEquals(ArrivalReadiness.READY, result.arrivalReadiness)
    }
}
