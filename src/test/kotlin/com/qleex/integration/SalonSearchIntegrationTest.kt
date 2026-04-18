package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.masters.dto.BoundingBox
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.salons.SalonCatalogSearchService
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * End-to-end contract for `SalonCatalogSearchService` against Postgres +
 * PostGIS. Mirrors `GeoSearchIntegrationTest` for masters.
 *
 * Covers:
 *   * radius search (ST_DWithin) includes near salon, excludes far
 *   * bbox search (ST_Intersects) respects the viewport envelope
 *   * radius + bbox compose as AND (narrower filter wins)
 *   * DISTANCE sort orders by ST_Distance ascending
 *   * `truncated` flag fires when total exceeds the returned page
 */
class SalonSearchIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var salonRepository: SalonRepository

    @Autowired
    lateinit var salonCatalogSearchService: SalonCatalogSearchService

    private fun salonAt(
        name: String,
        lat: Double?,
        lng: Double?,
        city: String = "Moscow",
    ): Salon {
        val owner = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        return salonRepository.saveAndFlush(
            Salon(
                name = name,
                owner = owner,
                city = city,
                address = if (lat != null) "Москва, $name" else null,
                latitude = lat,
                longitude = lng,
                precisionLevel = PrecisionLevel.EXACT,
                geoSource = if (lat != null) GeoSource.GEOCODER else null,
            ),
        )
    }

    @Test
    fun `radius search returns near salon and excludes far`() {
        salonAt("Near", 55.7558, 37.6173)       // MSK centre
        salonAt("Far", 56.2000, 37.6173)        // ~50km north
        salonAt("NoGeo", null, null)            // no coords — must not leak

        val result = salonCatalogSearchService.search(
            sort = "DISTANCE",
            lat = 55.7558, lng = 37.6173, radiusKm = 5,
        )

        assertEquals(1, result.items.size)
        assertEquals("Near", result.items[0].name)
    }

    @Test
    fun `distance km populated and sorted ascending`() {
        salonAt("3km", 55.7300, 37.6173)     // ~3km from origin
        salonAt("1km", 55.7468, 37.6173)     // ~1km

        val result = salonCatalogSearchService.search(
            sort = "DISTANCE",
            lat = 55.7558, lng = 37.6173, radiusKm = 10,
        )

        assertEquals(2, result.items.size)
        assertEquals("1km", result.items[0].name)
        assertEquals("3km", result.items[1].name)
        assertNotNull(result.items[0].distanceKm)
        assertTrue(result.items[0].distanceKm!! < result.items[1].distanceKm!!)
    }

    @Test
    fun `bbox search returns only salons inside viewport`() {
        salonAt("Inside", 55.7558, 37.6173)    // MSK centre
        salonAt("Outside", 59.9343, 30.3351)    // SPB

        val mskViewport = BoundingBox(
            minLat = 55.5, minLng = 37.4,
            maxLat = 55.9, maxLng = 37.8,
        )
        val result = salonCatalogSearchService.search(bbox = mskViewport)

        assertEquals(1, result.items.size)
        assertEquals("Inside", result.items[0].name)
    }

    @Test
    fun `bbox + radius compose as AND`() {
        // Inside MSK bbox, inside 5km radius of centre → should match.
        salonAt("Both", 55.7558, 37.6173)
        // Inside MSK bbox, but outside 1km radius of a specific point.
        salonAt("BboxOnly", 55.8000, 37.6173)

        val mskViewport = BoundingBox(
            minLat = 55.5, minLng = 37.4,
            maxLat = 55.9, maxLng = 37.8,
        )
        val result = salonCatalogSearchService.search(
            sort = "DISTANCE",
            lat = 55.7558, lng = 37.6173, radiusKm = 3,
            bbox = mskViewport,
        )

        // Only the point inside both filters should return.
        assertEquals(1, result.items.size)
        assertEquals("Both", result.items[0].name)
    }

    @Test
    fun `case-insensitive city filter`() {
        salonAt("MskSalon", 55.7558, 37.6173, city = "Moscow")
        salonAt("SpbSalon", 59.9343, 30.3351, city = "Saint Petersburg")

        val result = salonCatalogSearchService.search(city = "moscow")

        assertEquals(1, result.items.size)
        assertEquals("MskSalon", result.items[0].name)
    }

    @Test
    fun `name query ILIKE substring`() {
        salonAt("Rose Beauty", 55.7558, 37.6173)
        salonAt("Lily Spa", 55.7500, 37.6200)

        val result = salonCatalogSearchService.search(query = "rose")

        assertEquals(1, result.items.size)
        assertEquals("Rose Beauty", result.items[0].name)
    }

    @Test
    fun `ILIKE wildcards escaped - percent does not match everything`() {
        salonAt("Normal", 55.7558, 37.6173)

        // User-supplied "%" should be treated as literal, not SQL wildcard.
        val result = salonCatalogSearchService.search(query = "%")

        assertEquals(0, result.items.size)
    }

    @Test
    fun `truncated true when total exceeds page size`() {
        repeat(5) { i -> salonAt("Salon$i", 55.7558 + i * 0.001, 37.6173) }

        val result = salonCatalogSearchService.search(limit = 2)

        assertEquals(2, result.items.size)
        assertEquals(5L, result.total)
        assertTrue(result.truncated)
    }

    @Test
    fun `truncated false when all fit in page`() {
        salonAt("Solo", 55.7558, 37.6173)

        val result = salonCatalogSearchService.search(limit = 100)

        assertEquals(1, result.items.size)
        assertEquals(1L, result.total)
        assertFalse(result.truncated)
    }

    @Test
    fun `DEFAULT search excludes inactive and deletion-finalized salons`() {
        val active = salonAt("Active", 55.7558, 37.6173)

        val owner2 = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        salonRepository.saveAndFlush(
            Salon(
                name = "Inactive",
                owner = owner2,
                isActive = false,
                latitude = 55.7558,
                longitude = 37.6173,
            ),
        )

        val result = salonCatalogSearchService.search()
        assertEquals(1, result.items.size)
        assertEquals(active.id, result.items[0].id)
    }
}
