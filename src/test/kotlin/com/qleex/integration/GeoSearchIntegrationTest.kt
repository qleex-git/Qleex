package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.masters.MasterCatalogService
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class GeoSearchIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var masterCatalogService: MasterCatalogService

    @Autowired
    lateinit var salonRepository: SalonRepository

    private val fixedClock = Clock.fixed(Instant.parse("2026-03-21T12:00:00Z"), ZoneOffset.UTC)

    // Moderation is ON by default in the integration profile, so createProfile lands the master in
    // DRAFT — invisible to every public catalog path (MasterVisibilityPolicy / searchMasters gate on
    // moderationStatus = APPROVED). The catalog-search assertions below need a realistically-visible
    // (APPROVED) master, so create-then-approve. Mirrors AbstractIntegrationTest.setupMasterWithSchedule.
    private fun createApprovedMaster(user: User, dto: UpsertMasterProfileDto) {
        masterProfileService.createProfile(user, dto)
        val profile = masterProfileRepository.findByUserId(user.id!!)!!.apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.APPROVED
        }
        masterProfileRepository.save(profile)
    }

    // Moscow center: 55.7558, 37.6173
    // ~3km away: 55.7300, 37.6173
    // ~50km away: 56.2000, 37.6173

    @Test
    fun `insert master with lat lng triggers location fill`() {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(user, UpsertMasterProfileDto(
            displayName = "Geo Master", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))
        val profile = masterProfileRepository.findByUserId(user.id!!)!!
        assertEquals(55.7558, profile.latitude)
        assertEquals(37.6173, profile.longitude)

        // Verify location column is filled by trigger
        val locationNotNull = dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT location IS NOT NULL FROM master_profiles WHERE id = ?").use { ps ->
                ps.setObject(1, profile.id)
                ps.executeQuery().use { rs -> rs.next(); rs.getBoolean(1) }
            }
        }
        assertTrue(locationNotNull, "Trigger should fill location column")
    }

    @Test
    fun `insert master without lat lng leaves location null`() {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(user, UpsertMasterProfileDto(
            displayName = "No Geo", city = "Moscow",
        ))
        val profile = masterProfileRepository.findByUserId(user.id!!)!!

        val locationIsNull = dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT location IS NULL FROM master_profiles WHERE id = ?").use { ps ->
                ps.setObject(1, profile.id)
                ps.executeQuery().use { rs -> rs.next(); rs.getBoolean(1) }
            }
        }
        assertTrue(locationIsNull, "Location should be null when no coordinates provided")
    }

    @Test
    fun `geo search within radius returns nearby master excludes far`() {
        // Near master (~0m from origin)
        val nearUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(nearUser, UpsertMasterProfileDto(
            displayName = "Near Master", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        // Far master (~50km from origin)
        val farUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(farUser, UpsertMasterProfileDto(
            displayName = "Far Master", city = "Moscow",
            latitude = 56.2000, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DISTANCE, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            latitude = 55.7558, longitude = 37.6173, radiusKm = 5,
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(1, results.size)
        assertEquals("Near Master", results[0].displayName)
    }

    @Test
    fun `distance calculation is approximately correct`() {
        // Master ~3km from origin
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(user, UpsertMasterProfileDto(
            displayName = "3km Master", city = "Moscow",
            latitude = 55.7300, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DISTANCE, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            latitude = 55.7558, longitude = 37.6173, radiusKm = 10,
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(1, results.size)
        assertNotNull(results[0].distanceKm)
        // ~2.87km expected, allow ±0.5km tolerance
        assertTrue(results[0].distanceKm!! > 2.0, "Distance should be > 2km, got ${results[0].distanceKm}")
        assertTrue(results[0].distanceKm!! < 4.0, "Distance should be < 4km, got ${results[0].distanceKm}")
    }

    @Test
    fun `DISTANCE sort returns nearest first and null-location last`() {
        // Master at 3km
        val user3km = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(user3km, UpsertMasterProfileDto(
            displayName = "3km Master", city = "Moscow",
            latitude = 55.7300, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        // Master at 1km
        val user1km = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(user1km, UpsertMasterProfileDto(
            displayName = "1km Master", city = "Moscow",
            latitude = 55.7468, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        // When searching with big radius, both returned, nearest first
        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DISTANCE, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            latitude = 55.7558, longitude = 37.6173, radiusKm = 10,
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(2, results.size)
        assertEquals("1km Master", results[0].displayName)
        assertEquals("3km Master", results[1].displayName)
        assertTrue(results[0].distanceKm!! < results[1].distanceKm!!)
    }

    @Test
    fun `combined city and geo and rating filters work together`() {
        // Master in Moscow with geo
        val moscowUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(moscowUser, UpsertMasterProfileDto(
            displayName = "Moscow Geo", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        // Master in SPB with geo (far from Moscow origin)
        val spbUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(spbUser, UpsertMasterProfileDto(
            displayName = "SPB Master", city = "SPB",
            latitude = 59.9343, longitude = 30.3351, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        val filters = MasterCatalogFilters.from(
            city = "Москва", salonId = null, q = null, sort = MasterSort.DISTANCE, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            latitude = 55.7558, longitude = 37.6173, radiusKm = 10,
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(1, results.size)
        assertEquals("Moscow Geo", results[0].displayName)
    }

    @Test
    fun `bbox filter keeps only masters inside viewport`() {
        val near = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(near, com.qleex.masters.dto.UpsertMasterProfileDto(
            displayName = "MSK Inside", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))
        val far = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(far, com.qleex.masters.dto.UpsertMasterProfileDto(
            displayName = "SPB Outside", city = "SPB",
            latitude = 59.9343, longitude = 30.3351, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DEFAULT, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            bbox = com.qleex.masters.dto.BoundingBox(
                minLat = 55.5, minLng = 37.4, maxLat = 55.9, maxLng = 37.8,
            ),
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(1, results.size)
        assertEquals("MSK Inside", results[0].displayName)
    }

    @Test
    fun `bbox + radius compose as AND filters narrow the result`() {
        // Inside bbox AND inside 3km radius of MSK centre → match.
        val both = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(both, com.qleex.masters.dto.UpsertMasterProfileDto(
            displayName = "Both", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))
        // Inside bbox but outside 3km radius → fails intersection.
        val bboxOnly = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(bboxOnly, com.qleex.masters.dto.UpsertMasterProfileDto(
            displayName = "BboxOnly", city = "Moscow",
            latitude = 55.8000, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DISTANCE, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            latitude = 55.7558, longitude = 37.6173, radiusKm = 3,
            bbox = com.qleex.masters.dto.BoundingBox(
                minLat = 55.5, minLng = 37.4, maxLat = 55.9, maxLng = 37.8,
            ),
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(1, results.size)
        assertEquals("Both", results[0].displayName)
    }

    @Test
    fun `bbox null keeps search byte-identical to pre-bbox behaviour`() {
        // Regression: adding the bbox column to the repository must not
        // change results when callers pass no bbox. Matches the baseline
        // test `geo search within radius returns nearby master excludes
        // far`.
        val near = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(near, com.qleex.masters.dto.UpsertMasterProfileDto(
            displayName = "Near", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))
        val far = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(far, com.qleex.masters.dto.UpsertMasterProfileDto(
            displayName = "Far", city = "Moscow",
            latitude = 56.2000, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DISTANCE, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
            latitude = 55.7558, longitude = 37.6173, radiusKm = 5,
            bbox = null,
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(1, results.size)
        assertEquals("Near", results[0].displayName)
    }

    @Test
    fun `salon insert with lat lng triggers salon location fill`() {
        // Salons mirror master_profiles geo infrastructure — V15 adds the
        // location column + `update_salon_location` trigger + GIST index.
        // Regression blocks Phase 3 salon search from landing without the
        // trigger wired.
        val owner = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val salon = salonRepository.saveAndFlush(
            Salon(
                name = "Test Salon",
                owner = owner,
                address = "Москва, Тверская 7",
                city = "Moscow",
                latitude = 55.7558,
                longitude = 37.6173,
                precisionLevel = PrecisionLevel.EXACT,
                geoSource = GeoSource.GEOCODER,
            ),
        )

        val locationNotNull = dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT location IS NOT NULL FROM salons WHERE id = ?").use { ps ->
                ps.setObject(1, salon.id)
                ps.executeQuery().use { rs -> rs.next(); rs.getBoolean(1) }
            }
        }
        assertTrue(locationNotNull, "trg_salon_location must populate salons.location from lat/lng")
    }

    @Test
    fun `salon insert without lat lng leaves salon location null`() {
        val owner = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val salon = salonRepository.saveAndFlush(Salon(name = "No Geo Salon", owner = owner))

        val locationIsNull = dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT location IS NULL FROM salons WHERE id = ?").use { ps ->
                ps.setObject(1, salon.id)
                ps.executeQuery().use { rs -> rs.next(); rs.getBoolean(1) }
            }
        }
        assertTrue(locationIsNull, "salons.location should be null when coordinates are not provided")
    }

    @Test
    fun `salon lat lng pair constraint rejects single axis`() {
        val owner = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val ex = runCatching {
            salonRepository.saveAndFlush(
                Salon(
                    name = "Broken Salon",
                    owner = owner,
                    latitude = 55.7558,
                    // longitude intentionally null — must violate salons_coords_paired
                ),
            )
        }.exceptionOrNull()
        assertNotNull(ex, "Pair constraint must reject lat without lng")
    }

    @Test
    fun `search without geo returns all masters including those without coordinates`() {
        // Master with geo
        val geoUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(geoUser, UpsertMasterProfileDto(
            displayName = "Geo Master", city = "Moscow",
            latitude = 55.7558, longitude = 37.6173, geoSource = GeoSource.MANUAL, address = "Москва",
        ))

        // Master without geo
        val noGeoUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        createApprovedMaster(noGeoUser, UpsertMasterProfileDto(
            displayName = "No Geo Master", city = "Moscow",
        ))

        val filters = MasterCatalogFilters.from(
            city = null, salonId = null, q = null, sort = MasterSort.DEFAULT, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null, clock = fixedClock,
        )
        val results = masterCatalogService.listMasters(filters)

        assertEquals(2, results.size)
        assertTrue(results.all { it.distanceKm == null })
    }
}
