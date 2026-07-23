package com.qleex.masters

import com.qleex.auth.AccountContext
import com.qleex.bookings.NextSlotService
import com.qleex.intake.repository.IntakeFormRepository
import com.qleex.location.LandmarkService
import com.qleex.location.MasterPrivacyProjection
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterSearchProjection
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * Contract test: every public-facing read path in MasterCatalogService
 * must apply [MasterPrivacyProjection]. If someone refactors the
 * service and forgets to call the projection, this file fails — so the
 * privacy surface stays bounded to one projection call per entry point.
 *
 * We don't re-test MasterPrivacyProjection itself here (see
 * `com.qleex.location.MasterPrivacyProjectionTest` for that). We test
 * the *integration*: that the public endpoints pass viewerUserId=null
 * and that the resulting DTO never ships the raw address of a
 * GENERALIZED master.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterCatalogPrivacyTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var serviceVariantRepository: ServiceVariantRepository

    @Mock lateinit var nextSlotService: NextSlotService

    @Mock lateinit var intakeFormRepository: IntakeFormRepository

    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository

    @Mock lateinit var masterProfileService: MasterProfileService

    @Mock lateinit var landmarkService: LandmarkService

    private val clock = Clock.fixed(Instant.parse("2026-04-18T10:00:00Z"), ZoneOffset.UTC)

    private lateinit var catalogService: MasterCatalogService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000111")

    @BeforeEach
    fun setUp() {
        catalogService = MasterCatalogService(
            masterProfileRepository = masterProfileRepository,
            masterServiceRepository = masterServiceRepository,
            masterPortfolioPhotoRepository = masterPortfolioPhotoRepository,
            serviceVariantRepository = serviceVariantRepository,
            nextSlotService = nextSlotService,
            intakeFormRepository = intakeFormRepository,
            slugHistoryRepository = slugHistoryRepository,
            masterProfileService = masterProfileService,
            landmarkService = landmarkService,
            batchSlotAvailabilityService = org.mockito.Mockito.mock(com.qleex.bookings.BatchSlotAvailabilityService::class.java),
            slotEngine = org.mockito.Mockito.mock(com.qleex.bookings.SlotEngine::class.java),
            availabilityFlag = com.qleex.masters.MasterAvailabilityFeatureFlag(com.qleex.masters.MasterAvailabilityProperties()),
            meterRegistry = io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
            catalogProperties = MasterCatalogProperties(),
            clock = clock,
        )
    }

    private fun generalizedProfile(): MasterProfile {
        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER, status = UserStatus.ACTIVE)
        val p = MasterProfile(
            user = user,
            displayName = "Rose",
            city = "Moscow",
            address = "Москва, Тверская 7", // exact — must never leak anon
            shortAddress = "Тверская 7",
            latitude = 55.7650421,
            longitude = 37.6050987,
            precisionLevel = PrecisionLevel.GENERALIZED,
            geoSource = GeoSource.GEOCODER,
            accessNotes = mapOf("entrance" to "3", "intercom" to "4521"),
            landmark = "Рядом с м. Тверская",
        )
        val f = MasterProfile::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(p, masterId)
        p.isActive = true
        // V41 — catalog gate hides masters with NOT_SET taxStatus; set to NPD
        // so this fixture renders publicly. The masking-test contract is
        // independent of tax-status; we just need the master to be visible.
        p.taxStatus = com.qleex.masters.enums.TaxStatus.NPD
        return p
    }

    @Test
    fun `getMasterProfile applies masking for GENERALIZED profile`() {
        val profile = generalizedProfile()
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(landmarkService.describeByLandmark(any(), any())).thenReturn("Рядом с м. Тверская")

        // Capture what MasterProfileService.buildProfileDto receives —
        // the critical check: `locationOverride` must be non-null and
        // contain masked data for a GENERALIZED + anon-viewer call.
        whenever(
            masterProfileService.buildProfileDto(
                profile = any(),
                filterRejected = any(),
                locationOverride = anyOrNull(),
            ),
        ).thenAnswer { inv ->
            val override = inv.getArgument<com.qleex.location.MasterLocationView?>(2)
            requireNotNull(override) { "buildProfileDto MUST receive a locationOverride for public call" }
            require(override.isMasked) { "locationOverride MUST be masked for GENERALIZED anon viewer" }
            require(override.address == null) { "address MUST be null for anon viewer; was ${override.address}" }
            require(override.accessNotes == null) { "accessNotes MUST be null for anon viewer" }
            // Snapped coords: 3-decimal precision.
            require(override.latitude == 55.765) { "latitude MUST be snapped to 3 decimals; was ${override.latitude}" }
            require(override.longitude == 37.605) { "longitude MUST be snapped to 3 decimals; was ${override.longitude}" }
            DUMMY_DTO
        }

        val result = catalogService.getMasterProfile(masterId)
        assertEquals(DUMMY_DTO, result)
    }

    @Test
    fun `getBySlug applies masking for GENERALIZED profile`() {
        val profile = generalizedProfile().apply { slug = "rose" }
        whenever(masterProfileRepository.findBySlug("rose")).thenReturn(profile)
        whenever(landmarkService.describeByLandmark(any(), any())).thenReturn("Рядом с м. Тверская")

        whenever(
            masterProfileService.buildProfileDto(
                profile = any(),
                filterRejected = any(),
                locationOverride = anyOrNull(),
            ),
        ).thenAnswer { inv ->
            val override = inv.getArgument<com.qleex.location.MasterLocationView?>(2)
            requireNotNull(override) { "buildProfileDto MUST receive locationOverride on slug lookup" }
            require(override.isMasked)
            require(override.address == null)
            DUMMY_DTO
        }

        val result = catalogService.getBySlug("rose") as MasterCatalogService.SlugLookupResult.Found
        assertEquals(DUMMY_DTO, result.dto)
    }

    @Test
    fun `listMasters masks coords + shortAddress for GENERALIZED rows`() {
        val projection = stubProjection(PrecisionLevel.GENERALIZED, 55.7650421, 37.6050987)
        whenever(
            masterProfileRepository.searchMasters(
                query = anyOrNull(), city = anyOrNull(), salonId = anyOrNull(), sort = any(),
                category = anyOrNull(), priceMinKopecks = anyOrNull(), priceMaxKopecks = anyOrNull(),
                minRating = anyOrNull(), availableToday = any(), today = anyOrNull(),
                todayDow = anyOrNull(), lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
                requireTax = any(), specialization = anyOrNull(), tiered = any(),
                metro = anyOrNull(), district = anyOrNull(),),
        ).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(nextSlotService.findNextSlotBatch(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(emptyMap())

        val filters = com.qleex.masters.dto.MasterCatalogFilters.from(
            city = null, salonId = null, q = null,
            sort = com.qleex.masters.enums.MasterSort.DEFAULT, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null,
            clock = clock,
        )
        val result = catalogService.listMasters(filters)
        assertEquals(1, result.size)
        val row = result[0]

        // Contract: summary never ships raw coords for GENERALIZED.
        assertNotNull(row.latitude)
        assertEquals(55.765, row.latitude!!, 0.0001, "lat MUST be snapped to 3 decimals")
        assertEquals(37.605, row.longitude!!, 0.0001, "lng MUST be snapped to 3 decimals")
        // shortAddress falls through to landmark (the projection's
        // landmark column — projection returned "near metro Тверская").
        assertEquals("Рядом с м. Тверская", row.shortAddress)
    }

    @Test
    fun `listMasters preserves EXACT salon coords`() {
        // EXACT salons are public businesses — never masked, regardless
        // of viewer.
        val projection = stubProjection(PrecisionLevel.EXACT, 55.7650421, 37.6050987)
        whenever(
            masterProfileRepository.searchMasters(
                query = anyOrNull(), city = anyOrNull(), salonId = anyOrNull(), sort = any(),
                category = anyOrNull(), priceMinKopecks = anyOrNull(), priceMaxKopecks = anyOrNull(),
                minRating = anyOrNull(), availableToday = any(), today = anyOrNull(),
                todayDow = anyOrNull(), lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
                requireTax = any(), specialization = anyOrNull(), tiered = any(),
                metro = anyOrNull(), district = anyOrNull(),),
        ).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(nextSlotService.findNextSlotBatch(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(emptyMap())

        val filters = com.qleex.masters.dto.MasterCatalogFilters.from(
            city = null, salonId = null, q = null,
            sort = com.qleex.masters.enums.MasterSort.DEFAULT, category = null,
            priceMin = null, priceMax = null, minRating = null, availableToday = null,
            clock = clock,
        )
        val result = catalogService.listMasters(filters)
        assertEquals(1, result.size)
        val row = result[0]

        // Unmasked: full precision preserved.
        assertEquals(55.7650421, row.latitude!!, 0.00001)
        assertEquals(37.6050987, row.longitude!!, 0.00001)
        assertFalse(row.shortAddress == null || row.shortAddress == "")
    }

    @Test
    fun `MasterProfileDto nulls the master-only settings on the public generalized view`() {
        val profile = generalizedProfile().apply {
            slotStepMinutes = 60
            maxBookingsPerDay = 4
        }

        // Owner / master-cabinet view (no locationOverride) — settings are visible.
        val own = MasterProfileDto.from(profile, emptyList(), emptyList(), emptyList())
        assertEquals(60, own.slotStepMinutes)
        assertEquals(4, own.maxBookingsPerDay)

        // Public (generalized) view — the same masking rule as maxBookingsPerDay:
        // a client consumes computed slots, never the master's capacity settings.
        val masked = MasterProfileDto.from(
            profile, emptyList(), emptyList(), emptyList(),
            locationOverride = com.qleex.location.MasterLocationView(
                address = null,
                shortAddress = "Тверская",
                latitude = 55.765,
                longitude = 37.605,
                landmark = "Рядом с м. Тверская",
                accessNotes = null,
                precisionLevel = PrecisionLevel.GENERALIZED,
                isMasked = true,
            ),
        )
        assertNull(masked.slotStepMinutes, "slotStepMinutes must never leak on the public view")
        assertNull(masked.maxBookingsPerDay)
    }

    private fun stubProjection(
        precision: PrecisionLevel,
        lat: Double,
        lng: Double,
    ): MasterSearchProjection = object : MasterSearchProjection {
        override fun getId() = masterId
        override fun getDisplayName() = "Rose"
        override fun getAvatarUrl() = null
        override fun getBio() = null
        override fun getCity() = "Moscow"
        override fun getIsFeatured() = false
        override fun getSalonId() = null
        override fun getSalonName() = null
        override fun getAvgRating() = 0.0
        override fun getReviewCount() = 0L
        override fun getBookingCount() = 0L
        override fun getSlug() = null
        override fun getVacationStart() = null
        override fun getVacationEnd() = null
        override fun getFavoritesCount() = 0
        override fun getTimezone() = "Europe/Moscow"
        override fun getBufferMinutes() = 0
        override fun getSlotStepMinutes() = 15
        override fun getSlotType() = "FIXED"
        override fun getLatitude() = lat
        override fun getLongitude() = lng
        override fun getDistanceMeters() = null
        override fun getAvgResponseMinutes() = null
        override fun getChatResponseAvgMinutes(): Double? = null
        override fun getChatResponseCount(): Int? = null
        override fun getLastActiveAt() = null
        override fun getCreatedAt() = Instant.parse("2026-04-01T10:00:00Z")
        override fun getProfileType() = "INDIVIDUAL"
        override fun getWorkingSince(): Int? = null
        override fun getBookings30dCount(): Int = 0
        override fun getInnVerified(): Boolean = false
        override fun getPrecisionLevel() = precision.name
        override fun getShortAddress() = "Тверская 7"
        override fun getUserId() = UUID.randomUUID()
        override fun getLandmark() = "Рядом с м. Тверская"
        override fun getMatchTier(): Int = 0
    }

    companion object {
        private val DUMMY_DTO: MasterProfileDto = org.mockito.kotlin.mock()
    }
}
