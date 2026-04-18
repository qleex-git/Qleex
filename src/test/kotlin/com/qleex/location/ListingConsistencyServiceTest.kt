package com.qleex.location

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class ListingConsistencyServiceTest {

    private val now = Instant.parse("2026-04-18T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val service = ListingConsistencyService(clock)

    private fun perfectSalon() = LocationSnapshot(
        address = "Москва, Тверская 7",
        shortAddress = "Тверская 7",
        landmark = "Рядом с м. Тверская",
        city = "Moscow",
        latitude = 55.7650,
        longitude = 37.6050,
        precisionLevel = PrecisionLevel.EXACT,
        geoSource = GeoSource.GEOCODER,
        geoUpdatedAt = now,
        confidence = 0.95,
        accessNotes = mapOf("entrance" to "3", "floor" to "5"),
        displayName = "Салон красоты Rose",
        phone = "+7 (495) 123-45-67",
        hasHours = true,
    )

    @Test
    fun `fully populated salon scores 100`() {
        val result = service.compute(perfectSalon())
        assertEquals(100, result.score)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun `missing phone drops score by 25 and flags NO_PHONE`() {
        val snap = perfectSalon().copy(phone = null)
        val result = service.compute(snap)
        assertEquals(75, result.score)
        assertTrue(ListingIssue.NO_PHONE in result.issues)
    }

    @Test
    fun `missing hours drops 15 and flags NO_HOURS`() {
        val snap = perfectSalon().copy(hasHours = false)
        val result = service.compute(snap)
        assertEquals(85, result.score)
        assertTrue(ListingIssue.NO_HOURS in result.issues)
    }

    @Test
    fun `missing entrance flags NO_ENTRANCE`() {
        val snap = perfectSalon().copy(accessNotes = mapOf("floor" to "5"))
        val result = service.compute(snap)
        assertTrue(ListingIssue.NO_ENTRANCE in result.issues)
        assertEquals(85, result.score)
    }

    @Test
    fun `legal-form prefix flags NAME_UNCANONICAL`() {
        val snap = perfectSalon().copy(displayName = "ИП Иванова Салон красоты")
        val result = service.compute(snap)
        assertTrue(ListingIssue.NAME_UNCANONICAL in result.issues)
        assertEquals(90, result.score)
    }

    @Test
    fun `quotes around name flag NAME_UNCANONICAL`() {
        val snap = perfectSalon().copy(displayName = "\"Rose\"")
        val result = service.compute(snap)
        assertTrue(ListingIssue.NAME_UNCANONICAL in result.issues)
    }

    @Test
    fun `MANUAL geoSource flags ADDRESS_NON_DADATA`() {
        val snap = perfectSalon().copy(geoSource = GeoSource.MANUAL)
        val result = service.compute(snap)
        assertTrue(ListingIssue.ADDRESS_NON_DADATA in result.issues)
        assertEquals(85, result.score)
    }

    @Test
    fun `null landmark flags NO_LANDMARK`() {
        val snap = perfectSalon().copy(landmark = null)
        val result = service.compute(snap)
        assertTrue(ListingIssue.NO_LANDMARK in result.issues)
        assertEquals(90, result.score)
    }

    @Test
    fun `coordinates older than 365 days flag COORDINATES_STALE`() {
        val snap = perfectSalon().copy(geoUpdatedAt = now.minus(Duration.ofDays(400)))
        val result = service.compute(snap)
        assertTrue(ListingIssue.COORDINATES_STALE in result.issues)
        assertEquals(90, result.score)
    }

    @Test
    fun `null geoUpdatedAt counts as stale`() {
        val snap = perfectSalon().copy(geoUpdatedAt = null)
        val result = service.compute(snap)
        assertTrue(ListingIssue.COORDINATES_STALE in result.issues)
    }

    @Test
    fun `score never drops below zero`() {
        val snap = LocationSnapshot(
            address = null, shortAddress = null, landmark = null, city = null,
            latitude = null, longitude = null,
            precisionLevel = PrecisionLevel.NONE, geoSource = null,
            geoUpdatedAt = null, confidence = null, accessNotes = null,
            displayName = "",
            phone = null, hasHours = false,
        )
        val result = service.compute(snap)
        assertTrue(result.score >= 0)
        assertFalse(ListingIssue.ADDRESS_NON_DADATA in result.issues) // address is null, so skip
    }
}
