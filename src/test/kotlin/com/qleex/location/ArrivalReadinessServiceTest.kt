package com.qleex.location

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class ArrivalReadinessServiceTest {

    private val now = Instant.parse("2026-04-18T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val service = ArrivalReadinessService(clock)

    private fun snapshot(
        precisionLevel: PrecisionLevel = PrecisionLevel.EXACT,
        geoSource: GeoSource? = GeoSource.GEOCODER,
        geoUpdatedAt: Instant? = now,
        confidence: Double? = 0.95,
        accessNotes: Map<String, Any?>? = mapOf("entrance" to "3"),
        viewerIsOwnerOrStaff: Boolean = false,
    ) = LocationSnapshot(
        address = "Москва, Тверская 7",
        shortAddress = "Тверская 7",
        landmark = "Рядом с м. Тверская, Тверской район",
        city = "Moscow",
        latitude = 55.7650,
        longitude = 37.6050,
        precisionLevel = precisionLevel,
        geoSource = geoSource,
        geoUpdatedAt = geoUpdatedAt,
        confidence = confidence,
        accessNotes = accessNotes,
        viewerIsOwnerOrStaff = viewerIsOwnerOrStaff,
    )

    @Test
    fun `READY when exact + entrance + confident + fresh`() {
        assertEquals(ArrivalReadiness.READY, service.compute(snapshot()))
    }

    @Test
    fun `PRIVACY_HIDDEN trumps everything for anonymous viewer`() {
        val snap = snapshot(precisionLevel = PrecisionLevel.GENERALIZED)
        assertEquals(ArrivalReadiness.PRIVACY_HIDDEN, service.compute(snap))
    }

    @Test
    fun `GENERALIZED visible to owner is not hidden`() {
        val snap = snapshot(precisionLevel = PrecisionLevel.GENERALIZED, viewerIsOwnerOrStaff = true)
        // Owner sees exact-equivalent; when the underlying precision is
        // GENERALIZED but the viewer is owner/staff, we fall through to
        // the regular READY/NEEDS_DETAILS ladder — it's not privacy-hidden.
        assertEquals(ArrivalReadiness.NEEDS_DETAILS, service.compute(snap))
    }

    @Test
    fun `LOW_CONFIDENCE when geocoder confidence below threshold`() {
        assertEquals(
            ArrivalReadiness.LOW_CONFIDENCE,
            service.compute(snapshot(confidence = 0.5)),
        )
    }

    @Test
    fun `STALE when geo older than 180 days`() {
        val old = now.minus(Duration.ofDays(200))
        assertEquals(
            ArrivalReadiness.STALE,
            service.compute(snapshot(geoUpdatedAt = old)),
        )
    }

    @Test
    fun `NEEDS_DETAILS when entrance missing`() {
        assertEquals(
            ArrivalReadiness.NEEDS_DETAILS,
            service.compute(snapshot(accessNotes = null)),
        )
    }

    @Test
    fun `NEEDS_DETAILS when only comment present but no entrance`() {
        assertEquals(
            ArrivalReadiness.NEEDS_DETAILS,
            service.compute(snapshot(accessNotes = mapOf("comment" to "хорошо видно с улицы"))),
        )
    }

    @Test
    fun `null confidence does not mark LOW_CONFIDENCE or STALE on its own`() {
        // No confidence, no updatedAt (e.g. legacy row written before V17).
        // Should land in NEEDS_DETAILS via the default branch, not crash.
        val snap = snapshot(confidence = null, geoUpdatedAt = null, accessNotes = null)
        assertEquals(ArrivalReadiness.NEEDS_DETAILS, service.compute(snap))
    }

    @Test
    fun `fresh but no confidence still READY when entrance present`() {
        // Legacy profile: entrance provided manually by owner, no confidence
        // signal. Should be READY — we can't penalise what we don't measure.
        val snap = snapshot(confidence = null, geoUpdatedAt = now)
        assertEquals(ArrivalReadiness.READY, service.compute(snap))
    }

    @Test
    fun `privacy check comes before confidence`() {
        // Even if pin is low-confidence, anon viewer must see PRIVACY_HIDDEN
        // first — we never want to reveal "this master's address is fuzzy"
        // before we've even decided to reveal the address at all.
        val snap = snapshot(precisionLevel = PrecisionLevel.GENERALIZED, confidence = 0.3)
        assertEquals(ArrivalReadiness.PRIVACY_HIDDEN, service.compute(snap))
    }
}
