package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.location.LandmarkService
import com.qleex.masters.MasterCatalogService
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.MasterSort
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock

/**
 * Real-Postgres contract for the Moscow-market district / metro catalog filter.
 * Proves the spatial EXISTS over `public.landmarks` (ST_DWithin on a landmark
 * radius) actually selects masters by their point — which a mocked repository
 * cannot. Also asserts cache-key isolation at the [MasterCatalogService] layer.
 *
 * Landmark seed rows are NOT truncated by [AbstractIntegrationTest.cleanDatabase],
 * so every test inserts its own uniquely-named test landmarks and clears them first.
 */
class MasterCatalogLandmarkFilterIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var masterCatalogService: MasterCatalogService

    @Autowired
    lateinit var landmarkService: LandmarkService

    @Autowired
    lateinit var cacheManager: CacheManager

    private val clock: Clock = Clock.systemUTC()

    // Red-Square-ish anchor point shared by the test METRO + DISTRICT landmarks.
    private val anchorLat = 55.7558
    private val anchorLng = 37.6173

    @BeforeEach
    fun seedLandmarks() {
        // The integration suite shares one Redis container (static), so catalog /
        // landmark caches survive between methods and classes — clear them so a
        // prior method's cached list can't be served for this method's data.
        cacheManager.cacheNames.forEach { cacheManager.getCache(it)?.clear() }
        jdbcTemplate.update("DELETE FROM public.landmarks WHERE name LIKE 'ITTest%'")
        // METRO with a tight 1000m radius.
        insertLandmark("ITTestMetro", "METRO", anchorLat, anchorLng, 1000)
        // DISTRICT with a wider 3000m radius.
        insertLandmark("ITTestDistrict", "DISTRICT", anchorLat, anchorLng, 3000)
    }

    private fun insertLandmark(name: String, type: String, lat: Double, lng: Double, radius: Int) {
        jdbcTemplate.update(
            """
            INSERT INTO public.landmarks (id, type, name, city, location, radius_meters, created_at)
            VALUES (gen_random_uuid(), ?, ?, 'Moscow',
                    ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, NOW())
            """.trimIndent(),
            type, name, lng, lat, radius,
        )
    }

    private fun newMaster(name: String, lat: Double?, lng: Double?): MasterProfile {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        return masterProfileRepository.save(
            MasterProfile(user = user, displayName = name, city = "Москва").apply {
                latitude = lat
                longitude = lng
            },
        )
    }

    @Test
    fun `metro filter returns only masters inside the landmark radius`() {
        // ~30m from anchor → inside 1000m metro.
        newMaster("Inside", 55.7560, 37.6175)
        // ~2.5km from anchor → outside 1000m metro, inside 3000m district.
        newMaster("Mid", 55.7700, 37.6500)
        // far away → outside both.
        newMaster("Far", 55.9000, 38.2000)
        // no coordinates → excluded whenever a landmark filter is present.
        newMaster("NoCoords", null, null)

        val metro = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, metro = "ITTestMetro",
        )
        assertEquals(listOf("Inside"), metro.map { it.getDisplayName() })

        // Case-insensitive on the landmark name.
        val metroLower = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, metro = "ittestmetro",
        )
        assertEquals(listOf("Inside"), metroLower.map { it.getDisplayName() })
    }

    @Test
    fun `district filter returns all masters inside the wider radius`() {
        newMaster("Inside", 55.7560, 37.6175)
        newMaster("Mid", 55.7700, 37.6500)
        newMaster("Far", 55.9000, 38.2000)
        newMaster("NoCoords", null, null)

        val district = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, district = "ITTestDistrict",
        )
        assertEquals(setOf("Inside", "Mid"), district.map { it.getDisplayName() }.toSet())
    }

    @Test
    fun `absent landmark filters leave the result set unchanged and exclude no coord master`() {
        newMaster("Inside", 55.7560, 37.6175)
        newMaster("Mid", 55.7700, 37.6500)
        newMaster("NoCoords", null, null)

        // No metro/district → hot path: all three active masters returned,
        // including the coordinate-less one.
        val all = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false,
        )
        assertEquals(setOf("Inside", "Mid", "NoCoords"), all.map { it.getDisplayName() }.toSet())
    }

    @Test
    fun `null coordinate master is excluded under a filter without SQL error`() {
        newMaster("NoCoords", null, null)

        val metro = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, metro = "ITTestMetro",
        )
        assertTrue(metro.isEmpty())
    }

    @Test
    fun `unknown landmark name yields empty`() {
        newMaster("Inside", 55.7560, 37.6175)
        val none = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, metro = "NoSuchStation",
        )
        assertTrue(none.isEmpty())
    }

    @Test
    fun `cache keys isolate filtered from unfiltered catalog reads`() {
        newMaster("Inside", 55.7560, 37.6175)
        newMaster("Mid", 55.7700, 37.6500)
        newMaster("Far", 55.9000, 38.2000)

        val unfilteredFilters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DEFAULT, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = clock,
        )
        // Populate the unfiltered cache entry FIRST — a colliding key would then
        // serve this list back for the metro query below.
        val unfiltered = masterCatalogService.listMasters(unfilteredFilters)
        assertEquals(setOf("Inside", "Mid", "Far"), unfiltered.map { it.displayName }.toSet())

        val metroFilters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DEFAULT, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = clock,
            metro = "ITTestMetro",
        )
        val metro = masterCatalogService.listMasters(metroFilters)

        // If the metro field were missing from the cache key, this would return
        // the cached unfiltered list of 3.
        assertEquals(listOf("Inside"), metro.map { it.displayName })
        assertFalse(metro.size == unfiltered.size, "filtered result must not equal the cached unfiltered list")
    }

    @Test
    fun `landmark option list is distinct and name-ordered per type`() {
        insertLandmark("ITTestMetro", "METRO", anchorLat, anchorLng, 1000) // duplicate name row
        insertLandmark("ITTestMetroB", "METRO", anchorLat, anchorLng, 1000)

        val metros = landmarkService.listLandmarkOptions("METRO").map { it.name }
        // ITTest* rows present, distinct (duplicate ITTestMetro collapsed), sorted.
        val itMetros = metros.filter { it.startsWith("ITTest") }
        assertEquals(listOf("ITTestMetro", "ITTestMetroB"), itMetros)
        assertEquals(itMetros.distinct(), itMetros)

        val districts = landmarkService.listLandmarkOptions("district").map { it.name } // lower ok
        assertTrue(districts.contains("ITTestDistrict"))
    }

    @Test
    fun `landmark option list rejects an invalid type`() {
        assertThrows(IllegalArgumentException::class.java) {
            landmarkService.listLandmarkOptions("CITY")
        }
        assertThrows(IllegalArgumentException::class.java) {
            landmarkService.listLandmarkOptions("garbage")
        }
    }
}
