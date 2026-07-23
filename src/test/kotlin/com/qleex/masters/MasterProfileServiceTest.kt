package com.qleex.masters

import com.qleex.auth.AccountContext
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.OutboxService
import com.qleex.common.response.ErrorCode
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.dto.*
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.MasterSlugHistory
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterSearchProjection
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterProfileServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var storageService: StorageService

    @Mock lateinit var slugService: SlugService

    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var userRepository: com.qleex.users.repository.UserRepository

    @Mock lateinit var nextSlotService: com.qleex.bookings.NextSlotService

    @Mock lateinit var landmarkService: com.qleex.location.LandmarkService

    @Mock lateinit var serviceVariantRepository: com.qleex.masters.repository.ServiceVariantRepository

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var systemCancellationService: com.qleex.bookings.SystemBookingCancellationService

    @Mock lateinit var bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator

    @Mock lateinit var addressGeocodingService: com.qleex.location.AddressGeocodingService

    private lateinit var service: MasterProfileService
    private lateinit var catalogService: MasterCatalogService
    private lateinit var serviceCrudService: MasterServiceCrudService
    private lateinit var portfolioService: MasterPortfolioService
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-09T12:00:00Z"), ZoneOffset.UTC)

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val photoId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private fun filters(
        city: String? = null,
        salonId: UUID? = null,
        q: String? = null,
        sort: MasterSort = MasterSort.DEFAULT,
        category: ServiceCategory? = null,
        priceMin: Int? = null,
        priceMax: Int? = null,
        minRating: Double? = null,
        availableToday: Boolean? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        radiusKm: Int? = null,
        tiered: Boolean = false,
    ) = MasterCatalogFilters.from(
        city = city, salonId = salonId, q = q, sort = sort, category = category,
        priceMin = priceMin, priceMax = priceMax, minRating = minRating,
        availableToday = availableToday, clock = fixedClock,
        latitude = latitude, longitude = longitude, radiusKm = radiusKm,
        tiered = tiered,
    )

    private fun testMasterProfile(user: com.qleex.users.entity.User = testUser(id = userId, role = Role.MASTER)): MasterProfile =
        MasterTestFixtures.masterProfile(user = user, displayName = "Test Master", id = masterId).apply {
            bio = "Bio text"
        }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService =
        MasterTestFixtures.masterService(master = master, id = serviceId)

    private fun mockProjection(
        id: UUID = masterId,
        displayName: String = "Test Master",
        avatarUrl: String? = null,
        bio: String? = "Bio text",
        city: String = "Moscow",
        isFeatured: Boolean = false,
        salonId: UUID? = null,
        salonName: String? = null,
        avgRating: Double = 0.0,
        reviewCount: Long = 0,
        distanceMeters: Double? = null,
    ): MasterSearchProjection = mock {
        on { getId() } doReturn id
        on { getDisplayName() } doReturn displayName
        on { getAvatarUrl() } doReturn avatarUrl
        on { getBio() } doReturn bio
        on { getCity() } doReturn city
        on { getIsFeatured() } doReturn isFeatured
        on { getSalonId() } doReturn salonId
        on { getSalonName() } doReturn salonName
        on { getAvgRating() } doReturn avgRating
        on { getReviewCount() } doReturn reviewCount
        on { getSlug() } doReturn null
        on { getVacationStart() } doReturn null
        on { getVacationEnd() } doReturn null
        on { getFavoritesCount() } doReturn 0
        on { getTimezone() } doReturn "UTC"
        on { getBufferMinutes() } doReturn 0
        on { getSlotStepMinutes() } doReturn 15
        on { getSlotType() } doReturn "FIXED"
        on { getDistanceMeters() } doReturn distanceMeters
        on { getAvgResponseMinutes() } doReturn null
        on { getLastActiveAt() } doReturn null
        on { getCreatedAt() } doReturn java.time.Instant.now()
        on { getProfileType() } doReturn "INDIVIDUAL"
    }

    @BeforeEach
    fun setUp() {
        whenever(slugService.generateSlug(any())).thenReturn("generated-slug")
        whenever(serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        service = MasterProfileService(
            masterProfileRepository,
            masterServiceRepository,
            masterScheduleRepository,
            masterPortfolioPhotoRepository,
            serviceVariantRepository,
            reviewRepository,
            slugService,
            slugHistoryRepository,
            bookingRepository,
            userAuthIdentityRepository,
            userRepository,
            intakeFormRepository,
            bookingOutcomeAggregator,
            mock<com.qleex.salons.repository.SalonRepository>(),
            com.qleex.common.config.CommissionProperties(promoDays = 90),
            com.qleex.masters.MasterModerationFeatureFlag(com.qleex.masters.MasterModerationProperties(enabled = false)),
            addressGeocodingService,
            fixedClock,
        )
        // V23 — updateProfile re-loads the profile under a pessimistic lock by id.
        // Delegate the lock query to whatever findByUserId is stubbed to return so
        // the existing update tests keep working without a per-test stub.
        whenever(masterProfileRepository.findByIdForUpdate(masterId))
            .thenAnswer { java.util.Optional.ofNullable(masterProfileRepository.findByUserId(userId)) }
        catalogService = MasterCatalogService(
            masterProfileRepository, masterServiceRepository, masterPortfolioPhotoRepository, serviceVariantRepository,
            nextSlotService, intakeFormRepository, slugHistoryRepository,
            service, landmarkService,
            mock<com.qleex.bookings.BatchSlotAvailabilityService>(),
            mock<com.qleex.bookings.SlotEngine>(),
            com.qleex.masters.MasterAvailabilityFeatureFlag(com.qleex.masters.MasterAvailabilityProperties()),
            io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
            MasterCatalogProperties(),
            fixedClock,
        )
        serviceCrudService = MasterServiceCrudService(
            masterServiceRepository, serviceVariantRepository, masterPortfolioPhotoRepository,
            bookingRepository, recurringBookingService,
            systemCancellationService, service, fixedClock,
        )
        portfolioService = MasterPortfolioService(
            masterPortfolioPhotoRepository, masterServiceRepository, masterProfileRepository,
            outboxService, storageService, com.qleex.storage.NoopCdnPurgeClient(), service,
            mock<com.qleex.storage.S3ImageMagicBytesValidator>(),
        )
    }

    // --- listMasters ---

    @Test
    fun `listMasters returns results from search query`() {
        val projection = mockProjection()
        val ms = testMasterService()
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(listOf(ms))

        val result = catalogService.listMasters(filters())

        assertEquals(1, result.size)
        assertEquals("Test Master", result[0].displayName)
        assertEquals(1, result[0].services.size)
        assertEquals("Haircut", result[0].services[0].title)
    }

    @Test
    fun `listMasters passes query param to repository`() {
        whenever(masterProfileRepository.searchMasters(eq("маник"), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        catalogService.listMasters(filters(q = "маник"))

        verify(masterProfileRepository).searchMasters(eq("маник"), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `listMasters passes city and salonId to repository`() {
        val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
        whenever(masterProfileRepository.searchMasters(isNull(), eq("Москва"), eq(salonId), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        catalogService.listMasters(filters(city = "Москва", salonId = salonId))

        verify(masterProfileRepository).searchMasters(isNull(), eq("Москва"), eq(salonId), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `listMasters passes sort param to repository`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("RATING"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        catalogService.listMasters(filters(sort = MasterSort.RATING))

        verify(masterProfileRepository).searchMasters(isNull(), isNull(), isNull(), eq("RATING"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `listMasters trims blank query to null`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        catalogService.listMasters(filters(q = "  "))

        verify(masterProfileRepository).searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `listMasters batch loads services for all masters`() {
        val id2 = UUID.fromString("00000000-0000-0000-0000-000000000011")
        val p1 = mockProjection(id = masterId, displayName = "Master 1")
        val p2 = mockProjection(id = id2, displayName = "Master 2")
        val ms1 = testMasterService()
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(listOf(p1, p2))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId, id2))).thenReturn(listOf(ms1))

        val result = catalogService.listMasters(filters())

        assertEquals(2, result.size)
        assertEquals(1, result[0].services.size)
        assertEquals(0, result[1].services.size)
        verify(masterServiceRepository).findAllByMasterIdInAndIsActiveTrue(listOf(masterId, id2))
    }

    @Test
    fun `listMasters returns isFeatured from projection`() {
        val projection = mockProjection(isFeatured = true)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = catalogService.listMasters(filters())

        assertTrue(result[0].isFeatured)
    }

    @Test
    fun `listMasters returns avgRating null when zero`() {
        val projection = mockProjection(avgRating = 0.0)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = catalogService.listMasters(filters())

        assertNull(result[0].averageRating)
    }

    @Test
    fun `listMasters returns avgRating when non-zero`() {
        val projection = mockProjection(avgRating = 4.5)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = catalogService.listMasters(filters())

        assertEquals(4.5, result[0].averageRating)
    }

    @Test
    fun `listMasters returns empty list when no results`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        val result = catalogService.listMasters(filters())

        assertTrue(result.isEmpty())
    }

    // --- getMasterProfile ---

    @Test
    fun `getMasterProfile returns profile dto`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = catalogService.getMasterProfile(masterId)

        assertEquals(masterId, result.id)
        assertEquals("Test Master", result.displayName)
    }

    @Test
    fun `getMasterProfile throws NotFoundException when not found`() {
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) { catalogService.getMasterProfile(masterId) }
    }

    // --- getMyProfile ---

    @Test
    fun `getMyProfile returns profile for current user`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.getMyProfile(user)

        assertEquals(masterId, result.id)
    }

    @Test
    fun `getMyProfile throws NotFoundException when no profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.getMyProfile(user) }
    }

    // --- createProfile ---

    @Test
    fun `createProfile saves new profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "New Master", city = "Санкт-Петербург", bio = "Bio")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        val result = service.createProfile(user, dto)

        assertEquals("New Master", result.displayName)
        assertEquals("Санкт-Петербург", result.city)
        // save called for initial create + updateCompleteness
        verify(masterProfileRepository, atLeast(1)).save(any<MasterProfile>())
    }

    private fun mockCreateRepos() {
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)
    }

    @Test
    fun `createProfile flags a manual address (no coords) as NEEDS_VERIFICATION`() {
        mockCreateRepos()
        val dto = UpsertMasterProfileDto(
            displayName = "Manual Master", city = "Москва",
            address = "Где-то у трёх берёз, дом без номера",
        )
        val result = service.createProfile(testUser(id = userId, role = Role.MASTER), dto)
        assertEquals("NEEDS_VERIFICATION", result.addressVerification)
    }

    @Test
    fun `createProfile marks a geocoded EXACT address VERIFIED`() {
        mockCreateRepos()
        val dto = UpsertMasterProfileDto(
            displayName = "Geo Master", city = "Москва",
            address = "Москва, ул. Тверская, д. 7",
            latitude = 55.7601, longitude = 37.6089,
            geoSource = com.qleex.masters.enums.GeoSource.GEOCODER,
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.EXACT,
        )
        val result = service.createProfile(testUser(id = userId, role = Role.MASTER), dto)
        assertEquals("VERIFIED", result.addressVerification)
    }

    @Test
    fun `createProfile flags an IMPORT-sourced address for review (unknown provenance)`() {
        mockCreateRepos()
        val dto = UpsertMasterProfileDto(
            displayName = "Imported Master", city = "Москва",
            address = "Москва, ул. Тверская, д. 7",
            latitude = 55.7601, longitude = 37.6089,
            geoSource = com.qleex.masters.enums.GeoSource.IMPORT,
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.EXACT,
        )
        val result = service.createProfile(testUser(id = userId, role = Role.MASTER), dto)
        assertEquals("NEEDS_VERIFICATION", result.addressVerification)
    }

    @Test
    fun `createProfile trusts a BROWSER-geolocated EXACT address (VERIFIED)`() {
        mockCreateRepos()
        val dto = UpsertMasterProfileDto(
            displayName = "Geo Master", city = "Москва",
            address = "Москва, ул. Тверская, д. 7",
            latitude = 55.7601, longitude = 37.6089,
            geoSource = com.qleex.masters.enums.GeoSource.BROWSER,
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.EXACT,
        )
        val result = service.createProfile(testUser(id = userId, role = Role.MASTER), dto)
        assertEquals("VERIFIED", result.addressVerification)
    }

    @Test
    fun `createProfile with no address leaves nothing to verify (VERIFIED)`() {
        mockCreateRepos()
        val dto = UpsertMasterProfileDto(displayName = "No Address", city = "Москва")
        val result = service.createProfile(testUser(id = userId, role = Role.MASTER), dto)
        assertEquals("VERIFIED", result.addressVerification)
    }

    @Test
    fun `createProfile geocodes a coordless typed address and persists the GEOCODER result`() {
        mockCreateRepos()
        whenever(addressGeocodingService.geocode(any())).thenReturn(
            com.qleex.location.GeocodeResult(
                56.1222, 47.2546, com.qleex.masters.enums.PrecisionLevel.EXACT, "fias-1", "kladr-1", 1.0,
            ),
        )
        val dto = UpsertMasterProfileDto(
            displayName = "Geo Backfill", city = "Чебоксары",
            address = "г Чебоксары, ул Ленина, 31", // no coords supplied
        )
        val result = service.createProfile(testUser(id = userId, role = Role.MASTER), dto)

        verify(addressGeocodingService).geocode(any())
        // A typed address with NO coords would be NEEDS_VERIFICATION; VERIFIED at
        // EXACT precision proves maybeGeocode stamped GEOCODER coords from DaData.
        assertEquals("EXACT", result.precisionLevel)
        assertEquals("VERIFIED", result.addressVerification)
    }

    @Test
    fun `createProfile does NOT geocode when coordinates are already supplied`() {
        mockCreateRepos()
        val dto = UpsertMasterProfileDto(
            displayName = "Has Coords", city = "Москва",
            address = "Москва, ул. Тверская, д. 7",
            latitude = 55.7601, longitude = 37.6089,
            geoSource = com.qleex.masters.enums.GeoSource.GEOCODER,
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.EXACT,
        )
        service.createProfile(testUser(id = userId, role = Role.MASTER), dto)
        verify(addressGeocodingService, never()).geocode(any())
    }

    @Test
    fun `createProfile sets fee promo deadline at clock now plus configured days`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "Promo Master", city = "Москва")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        val captor = argumentCaptor<MasterProfile>()
        whenever(masterProfileRepository.save(captor.capture())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        service.createProfile(user, dto)

        // First save() is the initial INSERT — that's where the promo deadline is set.
        val firstSaved = captor.firstValue
        val expected = fixedClock.instant().plus(java.time.Duration.ofDays(90))
        assertEquals(expected, firstSaved.feePromotionEndsAt)
        assertEquals(java.math.BigDecimal("5.00"), firstSaved.platformFeePercent)
    }

    @Test
    fun `getFeeStatus returns zero effective and remaining days while promo active`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val master = testMasterProfile(user).apply {
            platformFeePercent = java.math.BigDecimal("5.00")
            // 30 days into a 90-day promo, 60 days remain
            feePromotionEndsAt = fixedClock.instant().plus(java.time.Duration.ofDays(60))
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(master)

        val status = service.getFeeStatus(user)

        assertEquals(java.math.BigDecimal.ZERO, status.effectivePercent)
        assertEquals(java.math.BigDecimal("5.00"), status.platformFeePercent)
        assertEquals(60L, status.daysRemaining)
        assertEquals(master.feePromotionEndsAt, status.feePromotionEndsAt)
    }

    @Test
    fun `getFeeStatus returns post-promo rate after expiry`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val master = testMasterProfile(user).apply {
            platformFeePercent = java.math.BigDecimal("5.00")
            feePromotionEndsAt = fixedClock.instant().minus(java.time.Duration.ofDays(1))
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(master)

        val status = service.getFeeStatus(user)

        assertEquals(java.math.BigDecimal("5.00"), status.effectivePercent)
        assertEquals(null, status.daysRemaining)
    }

    @Test
    fun `getFeeStatus handles Founding lifetime (zero rate, no promo)`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val master = testMasterProfile(user).apply {
            platformFeePercent = java.math.BigDecimal.ZERO
            feePromotionEndsAt = null
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(master)

        val status = service.getFeeStatus(user)

        assertEquals(java.math.BigDecimal.ZERO, status.effectivePercent)
        assertEquals(java.math.BigDecimal.ZERO, status.platformFeePercent)
        assertEquals(null, status.daysRemaining)
        assertEquals(null, status.feePromotionEndsAt)
    }

    @Test
    fun `createProfile throws when profile already exists`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "New Master", city = "Санкт-Петербург")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(testMasterProfile(user))

        assertThrows(BusinessRuleException::class.java) { service.createProfile(user, dto) }
    }

    // --- off-platform city ("моего города нет в списке") waitlist ---

    @Test
    fun `createProfile with cityPending creates a hidden DRAFT waitlist profile (cityId NULL)`() {
        val user = testUser(id = userId, role = Role.MASTER)
        // Урюпинск is deliberately NOT in CityRegistry — a normal create would throw
        // «не поддерживается». With cityPending the master is waitlisted instead.
        val dto = UpsertMasterProfileDto(displayName = "Мастер из Урюпинска", city = "Урюпинск", cityPending = true)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        val captor = argumentCaptor<MasterProfile>()
        whenever(masterProfileRepository.save(captor.capture())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        val result = service.createProfile(user, dto)

        val saved = captor.firstValue
        assertNull(saved.cityId, "off-platform city must have a NULL cityId")
        assertEquals("Урюпинск", saved.city)
        // FORCED to DRAFT even though the moderation flag is OFF in this test — otherwise a
        // cityId=null APPROVED profile would leak into the public catalog.
        assertEquals(com.qleex.masters.enums.MasterModerationStatus.DRAFT, saved.moderationStatus)
        assertNull(saved.submittedAt, "a waitlisted profile is not submitted for review")
        assertEquals("Урюпинск", result.city)
    }

    @Test
    fun `createProfile still rejects an unsupported city when cityPending is false`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        // Same off-platform city, but WITHOUT the explicit waitlist opt-in → must still throw,
        // preserving the existing CityRegistry gate (the flag is the only thing that relaxes it).
        val dto = UpsertMasterProfileDto(displayName = "X", city = "Урюпинск", cityPending = false)

        assertThrows(BusinessRuleException::class.java) { service.createProfile(user, dto) }
    }

    @Test
    fun `a pending-city DRAFT never auto-submits to PENDING even when go-live-ready`() {
        // The leak-proof guard: with moderation ENABLED, a normal DRAFT auto-submits to PENDING
        // once it has location + services + schedule. A cityId=null (off-platform) profile must NOT —
        // it stays hidden until the city is launched.
        val moderatedService = serviceWithModerationOn()
        val profile = testMasterProfile().apply {
            cityId = null // off-platform / waitlisted
            address = "Урюпинск, ул. Главная, 1" // hasLocation() == true
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.DRAFT
        }
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)

        moderatedService.updateCompletenessFor(profile)

        assertEquals(
            com.qleex.masters.enums.MasterModerationStatus.DRAFT, profile.moderationStatus,
            "cityId=null profile must stay DRAFT (never auto-submit) — the catalog-leak guard",
        )
        assertNull(profile.submittedAt)
    }

    @Test
    fun `updateProfile keeps a REJECTED off-platform profile OUT of the moderation queue (no catalog leak)`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            cityId = null // off-platform / waitlisted
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.REJECTED
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        // A waitlist edit (cityPending) of a REJECTED off-platform profile must NOT auto-resubmit
        // to PENDING — the normal REJECTED→PENDING flip would put a cityId=null profile in the queue
        // where an admin could approve it into the public catalog.
        val dto = UpsertMasterProfileDto(displayName = "Test Master", city = "Урюпинск", cityPending = true)

        service.updateProfile(user, dto)

        assertEquals(com.qleex.masters.enums.MasterModerationStatus.REJECTED, profile.moderationStatus)
        assertNull(profile.cityId)
    }

    // --- updateProfile ---

    @Test
    fun `updateProfile updates existing profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertMasterProfileDto(displayName = "Updated", city = "Санкт-Петербург", bio = "New bio")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateProfile(user, dto)

        assertEquals("Updated", result.displayName)
        assertEquals("Санкт-Петербург", result.city)
    }

    @Test
    fun `updateProfile keeps a geocoded address VERIFIED when a non-geo field changes (geoSource not re-sent)`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            address = "Москва, ул. Тверская, д. 7"
            latitude = 55.7601; longitude = 37.6089
            geoSource = com.qleex.masters.enums.GeoSource.GEOCODER
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.EXACT
            addressVerification = com.qleex.masters.enums.AddressVerificationStatus.VERIFIED
        }
        // Edit-form/onboarding re-sends address + coords but omits geoSource (the read
        // DTO doesn't expose it). Must NOT flip VERIFIED → NEEDS_VERIFICATION.
        val dto = UpsertMasterProfileDto(
            displayName = "Updated", city = "Москва", bio = "New bio",
            address = "Москва, ул. Тверская, д. 7", latitude = 55.7601, longitude = 37.6089,
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateProfile(user, dto)

        assertEquals("VERIFIED", result.addressVerification)
        assertEquals(com.qleex.masters.enums.GeoSource.GEOCODER, profile.geoSource)
    }

    @Test
    fun `updateProfile preserves an admin-approved VERIFIED status when geo is unchanged`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            address = "Где-то у трёх берёз, дом без номера" // hand-typed, MANUAL
            latitude = null; longitude = null
            geoSource = com.qleex.masters.enums.GeoSource.MANUAL
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.NONE
            addressVerification = com.qleex.masters.enums.AddressVerificationStatus.VERIFIED // admin APPROVED
        }
        // Master edits an unrelated field (bio) — re-sends the SAME address, no coords.
        val dto = UpsertMasterProfileDto(
            displayName = "Test Master", city = "Москва", bio = "новое био",
            address = "Где-то у трёх берёз, дом без номера",
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateProfile(user, dto)

        // Must NOT bounce back to NEEDS_VERIFICATION — the admin decision is durable.
        assertEquals("VERIFIED", result.addressVerification)
        // Token-burn guard: an unrelated (bio) save that re-sends the SAME address
        // must NEVER call DaData — geocoding only fires when the address changes.
        verify(addressGeocodingService, never()).geocode(any())
    }

    @Test
    fun `updateProfile re-flags NEEDS_VERIFICATION when the address actually changes`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            address = "Старый адрес"
            geoSource = com.qleex.masters.enums.GeoSource.MANUAL
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.NONE
            addressVerification = com.qleex.masters.enums.AddressVerificationStatus.VERIFIED
        }
        val dto = UpsertMasterProfileDto(displayName = "Test Master", city = "Москва", address = "Совсем другой адрес")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateProfile(user, dto)

        assertEquals("NEEDS_VERIFICATION", result.addressVerification)
    }

    @Test
    fun `updateProfile preserves an opted-in EXACT precision when precisionLevel is not re-sent`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            profileType = com.qleex.masters.enums.MasterProfileType.INDIVIDUAL
            address = "Москва, ул. Тверская, д. 7"
            latitude = 55.7601; longitude = 37.6089
            geoSource = com.qleex.masters.enums.GeoSource.GEOCODER
            precisionLevel = com.qleex.masters.enums.PrecisionLevel.EXACT // master opted into exact
        }
        // Edit form re-sends address + coords but NOT precisionLevel.
        val dto = UpsertMasterProfileDto(
            displayName = "Test Master", city = "Москва",
            address = "Москва, ул. Тверская, д. 7", latitude = 55.7601, longitude = 37.6089,
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateProfile(user, dto)

        // Must NOT silently downgrade EXACT → GENERALIZED.
        assertEquals(com.qleex.masters.enums.PrecisionLevel.EXACT, profile.precisionLevel)
    }

    @Test
    fun `updateProfile throws NotFoundException when no profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.updateProfile(user, UpsertMasterProfileDto(displayName = "X", city = "Москва"))
        }
    }

    // --- updateBufferMinutes (targeted, no clobber) ---

    @Test
    fun `updateBufferMinutes sets buffer and preserves address and socials`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            address = "Москва, ул. Тверская, д. 7"
            latitude = 55.76; longitude = 37.60
            geoSource = com.qleex.masters.enums.GeoSource.GEOCODER
            socialInstagram = "myhandle"
            bufferMinutes = 0
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateBufferMinutes(user, 30)

        assertEquals(30, profile.bufferMinutes)
        assertEquals("Москва, ул. Тверская, д. 7", profile.address)
        assertEquals(55.76, profile.latitude)
        assertEquals(com.qleex.masters.enums.GeoSource.GEOCODER, profile.geoSource)
        assertEquals("myhandle", profile.socialInstagram)
    }

    @Test
    fun `updateBufferMinutes rejects out-of-range value`() {
        val user = testUser(id = userId, role = Role.MASTER)
        assertThrows(BusinessRuleException::class.java) { service.updateBufferMinutes(user, 121) }
        assertThrows(BusinessRuleException::class.java) { service.updateBufferMinutes(user, -1) }
    }

    @Test
    fun `updateBufferMinutes throws NotFoundException when no profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        assertThrows(NotFoundException::class.java) { service.updateBufferMinutes(user, 15) }
    }

    // --- feature #13: updateMaxBookingsPerDay (targeted anti-burnout cap, 0 = no limit) ---

    @Test
    fun `updateMaxBookingsPerDay sets the cap and maps 0 to unlimited (NULL), preserving the rest`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            address = "Москва, ул. Тверская, д. 7"
            socialInstagram = "myhandle"
            maxBookingsPerDay = null
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateMaxBookingsPerDay(user, 5)
        assertEquals(5, profile.maxBookingsPerDay)
        assertEquals("Москва, ул. Тверская, д. 7", profile.address) // not clobbered
        assertEquals("myhandle", profile.socialInstagram)

        service.updateMaxBookingsPerDay(user, 0) // 0 = no limit → NULL
        assertNull(profile.maxBookingsPerDay)
    }

    @Test
    fun `updateMaxBookingsPerDay rejects out-of-range value`() {
        val user = testUser(id = userId, role = Role.MASTER)
        assertThrows(BusinessRuleException::class.java) { service.updateMaxBookingsPerDay(user, 51) }
        assertThrows(BusinessRuleException::class.java) { service.updateMaxBookingsPerDay(user, -1) }
    }

    // --- «тип графика»: updateScheduleConfig (Feature 4) ---

    private fun stubBuildProfileDto() {
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
    }

    @Test
    fun `updateScheduleConfig sets a cyclic rotation`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        stubBuildProfileDto()

        service.updateScheduleConfig(
            user,
            com.qleex.masters.dto.SetScheduleConfigDto(
                scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC,
                cycleWorkDays = 2, cycleOffDays = 2,
                cycleAnchorDate = java.time.LocalDate.of(2026, 3, 16),
                cycleStartTime = java.time.LocalTime.of(10, 0),
                cycleEndTime = java.time.LocalTime.of(18, 0),
            ),
        )

        assertEquals(com.qleex.masters.enums.ScheduleType.CYCLIC, profile.scheduleType)
        assertEquals(2, profile.cycleWorkDays)
        assertEquals(2, profile.cycleOffDays)
        assertEquals(java.time.LocalDate.of(2026, 3, 16), profile.cycleAnchorDate)
        assertEquals(java.time.LocalTime.of(10, 0), profile.cycleStartTime)
    }

    @Test
    fun `updateScheduleConfig rejects a cyclic config missing required fields`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(testMasterProfile(user))
        // anchor / times omitted → BusinessRule, not a null-pointer or a bad row.
        assertThrows(BusinessRuleException::class.java) {
            service.updateScheduleConfig(
                user,
                com.qleex.masters.dto.SetScheduleConfigDto(
                    scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC,
                    cycleWorkDays = 2, cycleOffDays = 2,
                ),
            )
        }
    }

    @Test
    fun `updateScheduleConfig rejects a cyclic config where start is not before end`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(testMasterProfile(user))
        assertThrows(BusinessRuleException::class.java) {
            service.updateScheduleConfig(
                user,
                com.qleex.masters.dto.SetScheduleConfigDto(
                    scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC,
                    cycleWorkDays = 2, cycleOffDays = 2,
                    cycleAnchorDate = java.time.LocalDate.of(2026, 3, 16),
                    cycleStartTime = java.time.LocalTime.of(18, 0),
                    cycleEndTime = java.time.LocalTime.of(10, 0),
                ),
            )
        }
    }

    @Test
    fun `updateScheduleConfig back to WEEKLY clears the rotation`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC
            cycleWorkDays = 2; cycleOffDays = 2
            cycleAnchorDate = java.time.LocalDate.of(2026, 3, 16)
            cycleStartTime = java.time.LocalTime.of(10, 0)
            cycleEndTime = java.time.LocalTime.of(18, 0)
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        stubBuildProfileDto()

        service.updateScheduleConfig(
            user,
            com.qleex.masters.dto.SetScheduleConfigDto(scheduleType = com.qleex.masters.enums.ScheduleType.WEEKLY),
        )

        assertEquals(com.qleex.masters.enums.ScheduleType.WEEKLY, profile.scheduleType)
        assertNull(profile.cycleWorkDays)
        assertNull(profile.cycleAnchorDate)
        assertNull(profile.cycleStartTime)
    }

    // --- «шаг записи»: updateSlotStepMinutes (targeted, no clobber) ---

    @Test
    fun `updateSlotStepMinutes sets the step and preserves address, geo, socials and tags`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            address = "Москва, ул. Тверская, д. 7"
            latitude = 55.76; longitude = 37.60
            geoSource = com.qleex.masters.enums.GeoSource.GEOCODER
            socialInstagram = "myhandle"
            socialTelegram = "mytg"
            specializationTags = listOf("маникюр", "педикюр")
            slotStepMinutes = 15
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateSlotStepMinutes(user, 30)

        assertEquals(30, profile.slotStepMinutes)
        assertEquals(30, result.slotStepMinutes)
        // The whole reason this endpoint exists — the schedule page must not clobber these.
        assertEquals("Москва, ул. Тверская, д. 7", profile.address)
        assertEquals(55.76, profile.latitude)
        assertEquals(37.60, profile.longitude)
        assertEquals(com.qleex.masters.enums.GeoSource.GEOCODER, profile.geoSource)
        assertEquals("myhandle", profile.socialInstagram)
        assertEquals("mytg", profile.socialTelegram)
        assertEquals(listOf("маникюр", "педикюр"), profile.specializationTags)
    }

    @Test
    fun `updateSlotStepMinutes rejects a step outside the allowed set`() {
        val user = testUser(id = userId, role = Role.MASTER)
        assertThrows(BusinessRuleException::class.java) { service.updateSlotStepMinutes(user, 7) }
        assertThrows(BusinessRuleException::class.java) { service.updateSlotStepMinutes(user, 0) }
        assertThrows(BusinessRuleException::class.java) { service.updateSlotStepMinutes(user, 90) }
    }

    @Test
    fun `updateSlotStepMinutes throws NotFoundException when no profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        assertThrows(NotFoundException::class.java) { service.updateSlotStepMinutes(user, 15) }
    }

    // --- displayName is the single source of truth for the account name ---

    @Test
    fun `createProfile accepts any displayName and mirrors it onto the account name`() {
        mockCreateRepos()
        val user = testUser(id = userId, role = Role.MASTER, name = "Администратор")
        // Freely different from the registration name — no containment rule anymore.
        val dto = UpsertMasterProfileDto(displayName = "Студия Красоты", city = "Москва")

        val result = service.createProfile(user, dto)

        assertEquals("Студия Красоты", result.displayName)
        assertEquals("Студия Красоты", user.name) // account name follows the profile name
        verify(userRepository).save(user)
    }

    @Test
    fun `updateProfile does not re-save the account name when displayName is unchanged`() {
        // A full-snapshot save (e.g. profile-type switch) re-sends the same name — the guard must
        // avoid a spurious user write.
        val user = testUser(id = userId, role = Role.MASTER, name = "Анна Мастер")
        val profile = testMasterProfile(user).apply { displayName = "Анна Мастер" }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        val dto = UpsertMasterProfileDto(displayName = "Анна Мастер", city = "Москва", bio = "новое био")

        service.updateProfile(user, dto)

        verify(userRepository, never()).save(any())
    }

    @Test
    fun `updateProfile mirrors a changed displayName onto the account name`() {
        val user = testUser(id = userId, role = Role.MASTER, name = "Анна Мастер")
        val profile = testMasterProfile(user).apply { displayName = "Анна Мастер" }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        val dto = UpsertMasterProfileDto(displayName = "Салон Красоты", city = "Москва")

        val result = service.updateProfile(user, dto)

        assertEquals("Салон Красоты", result.displayName)
        assertEquals("Салон Красоты", user.name)
        verify(userRepository).save(user)
    }

    // --- addService ---

    @Test
    fun `addService creates and returns service dto`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = CreateMasterServiceDto(title = "Coloring", price = 3000, durationMinutes = 90)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer {
            val s = it.arguments[0] as MasterService
            TestIdHelper.setId(s, serviceId)
            s
        }

        val result = serviceCrudService.addService(user, dto)

        assertEquals("Coloring", result.title)
        assertEquals(3000, result.price) // price in rubles
        assertEquals(90, result.durationMinutes)
    }

    @Test
    fun `addService converts price to kopecks`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer {
            val s = it.arguments[0] as MasterService
            TestIdHelper.setId(s, serviceId)
            s
        }

        serviceCrudService.addService(user, CreateMasterServiceDto(title = "Cut", price = 1500, durationMinutes = 30))

        verify(masterServiceRepository).save(argThat<MasterService> { priceKopecks == 150000L })
    }

    // --- updateService ---

    @Test
    fun `updateService updates and returns dto`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val ms = testMasterService(profile)
        val dto = CreateMasterServiceDto(title = "New Name", price = 5000, durationMinutes = 120)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(ms)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        val result = serviceCrudService.updateService(user, serviceId, dto)

        assertEquals("New Name", result.title)
        assertEquals(5000, result.price)
    }

    @Test
    fun `updateService throws NotFoundException for unknown service`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            serviceCrudService.updateService(user, serviceId, CreateMasterServiceDto("X", 100, 30))
        }
    }

    // --- deleteService ---

    @Test
    fun `deleteService soft-deletes by setting isActive to false`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val ms = testMasterService(profile)
        assertTrue(ms.isActive)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(ms)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        serviceCrudService.deleteService(user, serviceId)

        assertFalse(ms.isActive)
        verify(masterServiceRepository).save(ms)
    }

    // --- addPortfolioPhoto ---

    @Test
    fun `addPortfolioPhoto saves and returns dto`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = AddPortfolioPhotoDto(url = "https://example.com/photo.jpg", sortOrder = 1)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(5)
        whenever(masterPortfolioPhotoRepository.save(any<MasterPortfolioPhoto>())).thenAnswer {
            val p = it.arguments[0] as MasterPortfolioPhoto
            TestIdHelper.setId(p, photoId)
            p
        }

        val result = portfolioService.addPortfolioPhoto(user, dto)

        assertEquals(photoId, result.id)
        assertEquals("https://example.com/photo.jpg", result.url)
        assertEquals(1, result.sortOrder)
    }

    @Test
    fun `addPortfolioPhoto throws when limit reached`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(20)

        assertThrows(BusinessRuleException::class.java) {
            portfolioService.addPortfolioPhoto(user, AddPortfolioPhotoDto(url = "https://example.com/x.jpg"))
        }
    }

    // --- deletePortfolioPhoto ---

    @Test
    fun `deletePortfolioPhoto deletes photo`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val photo = MasterPortfolioPhoto(master = profile, url = "url", sortOrder = 0)
        TestIdHelper.setId(photo, photoId)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(photo)

        portfolioService.deletePortfolioPhoto(user, photoId)

        verify(masterPortfolioPhotoRepository).delete(photo)
    }

    @Test
    fun `deletePortfolioPhoto throws when photo not found`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { portfolioService.deletePortfolioPhoto(user, photoId) }
    }

    // --- I25-A0: account context guard ---

    @Test
    fun `createProfile with CLIENT accountContext throws`() {
        val user = testUser(id = userId, role = Role.CLIENT, accountContext = AccountContext.CLIENT)
        val dto = UpsertMasterProfileDto(displayName = "Master", city = "Москва")

        assertThrows(IllegalArgumentException::class.java) { service.createProfile(user, dto) }
    }

    @Test
    fun `createProfile auto-generates slug`() {
        val user = testUser(id = userId, role = Role.MASTER, accountContext = AccountContext.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "Anna Nails", city = "Москва")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(slugService.generateSlug("Anna Nails")).thenReturn("anna-nails")
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.createProfile(user, dto)

        assertEquals("anna-nails", result.slug)
        verify(slugService).generateSlug("Anna Nails")
    }

    // --- updateSlug ---

    @Test
    fun `updateSlug changes slug and saves old to history`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.slug = "old-slug"
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(slugService.validate("new-slug", excludeMasterId = masterId))
            .thenReturn(SlugService.SlugValidationResult("new-slug"))
        whenever(slugHistoryRepository.existsBySlug("old-slug")).thenReturn(false)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(slugHistoryRepository.save(any<MasterSlugHistory>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateSlug(user, "new-slug")

        assertEquals("new-slug", result.slug)
        verify(slugHistoryRepository).save(argThat<MasterSlugHistory> {
            slug == "old-slug" && replacedBy == "new-slug"
        })
    }

    @Test
    fun `updateSlug same slug as current is no-op`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.slug = "same-slug"
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(slugService.validate("same-slug", excludeMasterId = masterId))
            .thenReturn(SlugService.SlugValidationResult("same-slug"))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateSlug(user, "same-slug")

        verify(slugHistoryRepository, never()).save(any())
    }

    @Test
    fun `updateSlug throws on taken slug`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.slug = "my-slug"
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(slugService.validate("taken", excludeMasterId = masterId))
            .thenReturn(SlugService.SlugValidationResult("taken", "This slug is already taken"))

        val ex = assertThrows(BusinessRuleException::class.java) { service.updateSlug(user, "taken") }
        assertEquals(ErrorCode.SLUG_TAKEN, ex.errorCode)
    }

    @Test
    fun `updateSlug does not duplicate history entry`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.slug = "old-slug"
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(slugService.validate("new-slug", excludeMasterId = masterId))
            .thenReturn(SlugService.SlugValidationResult("new-slug"))
        whenever(slugHistoryRepository.existsBySlug("old-slug")).thenReturn(true)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateSlug(user, "new-slug")

        verify(slugHistoryRepository, never()).save(any())
    }

    @Test
    fun `updateSlug cooldown throws within 7 days`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.slug = "current"
        profile.slugChangedAt = Instant.now().minus(java.time.Duration.ofDays(1))
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) { service.updateSlug(user, "new-slug") }
        assertEquals(ErrorCode.SLUG_COOLDOWN, ex.errorCode)
    }

    @Test
    fun `updateSlug owner can reclaim old slug`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.slug = "current-slug"
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(slugService.validate("old-slug", excludeMasterId = masterId))
            .thenReturn(SlugService.SlugValidationResult("old-slug"))
        whenever(slugHistoryRepository.existsBySlug("current-slug")).thenReturn(false)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(slugHistoryRepository.save(any<MasterSlugHistory>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.updateSlug(user, "old-slug")

        assertEquals("old-slug", result.slug)
    }

    // --- getBySlug ---

    @Test
    fun `getBySlug returns Found`() {
        val profile = testMasterProfile()
        profile.slug = "anna-nails"
        whenever(masterProfileRepository.findBySlug("anna-nails")).thenReturn(profile)
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = catalogService.getBySlug("anna-nails")

        assertTrue(result is MasterCatalogService.SlugLookupResult.Found)
    }

    @Test
    fun `getBySlug old slug returns Redirect`() {
        val profile = testMasterProfile()
        profile.slug = "new-slug"
        val history = MasterSlugHistory(master = profile, slug = "old-slug", replacedBy = "new-slug")
        whenever(masterProfileRepository.findBySlug("old-slug")).thenReturn(null)
        whenever(slugHistoryRepository.findBySlugAndActiveTrue("old-slug")).thenReturn(history)

        val result = catalogService.getBySlug("old-slug")

        assertTrue(result is MasterCatalogService.SlugLookupResult.Redirect)
        assertEquals("new-slug", (result as MasterCatalogService.SlugLookupResult.Redirect).newSlug)
    }

    @Test
    fun `getBySlug banned master returns 404`() {
        val user = testUser(id = userId, role = Role.MASTER, status = UserStatus.BANNED)
        val profile = testMasterProfile(user)
        profile.slug = "banned-slug"
        whenever(masterProfileRepository.findBySlug("banned-slug")).thenReturn(profile)

        assertThrows(NotFoundException::class.java) { catalogService.getBySlug("banned-slug") }
    }

    @Test
    fun `createProfile with MASTER accountContext succeeds`() {
        val user = testUser(id = userId, role = Role.MASTER, accountContext = AccountContext.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "Master", city = "Москва")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.createProfile(user, dto)

        assertEquals("Master", result.displayName)
    }

    // --- calculateCompleteness ---

    @Test
    fun `calculateCompleteness returns 20 for displayName+city only`() {
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test",
            city = "Москва",
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        val result = service.calculateCompleteness(profile)

        assertEquals(20, result)
    }

    @Test
    fun `calculateCompleteness returns 100 for fully filled profile`() {
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test",
            bio = "Bio text",
            avatarUrl = "https://example.com/avatar.jpg",
            city = "Москва",
            address = "ул. Тестовая, д. 1",
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(true)

        val result = service.calculateCompleteness(profile)

        assertEquals(100, result)
    }

    @Test
    fun `calculateCompleteness is 90 when go-live-ready (required done, no optional)`() {
        // name+city+address+services+schedule = the REQUIRED set → exactly 90%; the last 10% is
        // bio/avatar/portfolio. This is the intended "you're bookable" milestone.
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test",
            city = "Москва",
            address = "ул. Тестовая, д. 1",
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        assertEquals(90, service.calculateCompleteness(profile))
    }

    @Test
    fun `calculateCompleteness scores partial profiles correctly`() {
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test",
            bio = "Bio",
            city = "Москва",
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        // displayName(10) + city(10) + services(25) + bio(4) = 49 (no address, no schedule, no avatar/portfolio)
        val result = service.calculateCompleteness(profile)

        assertEquals(49, result)
    }

    // --- moderation DRAFT gate: auto-submit when go-live-ready (createProfile→DRAFT covered below) ---

    @Test
    fun `a DRAFT profile auto-submits to PENDING once go-live-ready`() {
        val svc = serviceWithModerationOn()
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test", city = "Москва", cityId = "moscow", address = "ул. Тестовая, д. 1",
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.DRAFT,
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        svc.updateCompletenessFor(profile)

        assertEquals(com.qleex.masters.enums.MasterModerationStatus.PENDING, profile.moderationStatus)
        assertNotNull(profile.submittedAt)
    }

    @Test
    fun `a DRAFT profile stays DRAFT until the required set is complete`() {
        val svc = serviceWithModerationOn()
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test", city = "Москва", cityId = "moscow", // no address
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.DRAFT,
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        svc.updateCompletenessFor(profile)

        assertEquals(com.qleex.masters.enums.MasterModerationStatus.DRAFT, profile.moderationStatus)
        assertNull(profile.submittedAt)
    }

    @Test
    fun `updateCompletenessFor never reverts a PENDING or APPROVED profile to DRAFT`() {
        val svc = serviceWithModerationOn()
        // Even with nothing filled in, an already-submitted/approved profile must not go backwards.
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        for (status in listOf(
            com.qleex.masters.enums.MasterModerationStatus.PENDING,
            com.qleex.masters.enums.MasterModerationStatus.APPROVED,
        )) {
            val profile = MasterProfile(
                user = testUser(id = userId, role = Role.MASTER),
                displayName = "Test", city = "Москва", cityId = "moscow",
                moderationStatus = status,
            )
            TestIdHelper.setId(profile, masterId)
            svc.updateCompletenessFor(profile)
            assertEquals(status, profile.moderationStatus)
        }
    }

    @Test
    fun `calculateCompleteness counts a service radius as the location requirement`() {
        // выезд master: no street address, but a service radius → location satisfied → 90% (go-live).
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test", city = "Москва", serviceRadiusKm = 5,
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        assertEquals(90, service.calculateCompleteness(profile))
    }

    @Test
    fun `a DRAFT mobile master (service radius, no address) auto-submits to PENDING`() {
        val svc = serviceWithModerationOn()
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test", city = "Москва", cityId = "moscow", serviceRadiusKm = 7, // no address, выезд
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.DRAFT,
        )
        TestIdHelper.setId(profile, masterId)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        svc.updateCompletenessFor(profile)

        assertEquals(com.qleex.masters.enums.MasterModerationStatus.PENDING, profile.moderationStatus)
    }

    @Test
    fun `updateProfile recalculates completeness`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertMasterProfileDto(displayName = "Updated", city = "Санкт-Петербург", bio = "New bio")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        service.updateProfile(user, dto)

        // save called for updateProfile + updateCompleteness
        verify(masterProfileRepository, atLeast(2)).save(any<MasterProfile>())
    }

    @Test
    fun `addPortfolioPhoto recalculates completeness`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = AddPortfolioPhotoDto(url = "https://example.com/photo.jpg", sortOrder = 1)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(5)
        whenever(masterPortfolioPhotoRepository.save(any<MasterPortfolioPhoto>())).thenAnswer {
            val p = it.arguments[0] as MasterPortfolioPhoto
            TestIdHelper.setId(p, photoId)
            p
        }
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(true)

        portfolioService.addPortfolioPhoto(user, dto)

        verify(masterProfileRepository).save(argThat<MasterProfile> { profileCompletenessPercent > 0 })
    }

    @Test
    fun `deletePortfolioPhoto recalculates completeness`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val photo = MasterPortfolioPhoto(master = profile, url = "url", sortOrder = 0)
        TestIdHelper.setId(photo, photoId)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(photo)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        portfolioService.deletePortfolioPhoto(user, photoId)

        verify(masterProfileRepository).save(any<MasterProfile>())
    }

    // --- getMasterStats ---

    private fun mockOutcome(
        completed: Long = 0, cancelledByClient: Long = 0, cancelledByMaster: Long = 0,
        noShow: Long = 0, pending: Long = 0, confirmed: Long = 0,
        cancelledBySystem: Long = 0, clientArrived: Long = 0,
    ) = com.qleex.analytics.BookingOutcomeAggregator.BookingOutcome(
        pending = pending, confirmed = confirmed, completed = completed,
        cancelledByClient = cancelledByClient, cancelledByMaster = cancelledByMaster,
        cancelledBySystem = cancelledBySystem, noShow = noShow, clientArrived = clientArrived,
    )

    @Test
    fun `getMasterStats delegates to BookingOutcomeAggregator`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        val outcome = mockOutcome(completed = 18, cancelledByClient = 3, cancelledByMaster = 2, noShow = 2)
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(4.5)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(10L)

        val result = service.getMasterStats(user)

        assertEquals(25L, result.totalBookings)
        assertEquals(18L, result.completedBookings)
        assertEquals(3L, result.cancelledByClient)
        assertEquals(2L, result.cancelledByMaster)
        assertEquals(2L, result.noShowCount)
        assertEquals(4.5, result.averageRating)
        assertEquals(10L, result.reviewCount)
        verify(bookingOutcomeAggregator).aggregate(any(), eq(masterId))
    }

    @Test
    fun `getMasterStats returns null completionRate when denominator below threshold`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        // denominator = completed(3) + cancelledByMaster(0) + noShow(0) = 3 < 10
        val outcome = mockOutcome(completed = 3, cancelledByClient = 1)
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.getMasterStats(user)

        assertNull(result.completionRate)
    }

    @Test
    fun `getMasterStats returns correct completionRate when denominator at least 10`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        // denominator = 15 + 1 + 1 = 17 >= 10, rate = 15/17*100 = 88.23 → toInt = 88
        val outcome = mockOutcome(completed = 15, cancelledByClient = 3, cancelledByMaster = 1, noShow = 1)
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.getMasterStats(user)

        assertEquals(88, result.completionRate)
    }

    @Test
    fun `getMasterStats client-cancel-heavy case returns null completionRate`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        // 15 total but 12 client cancels → denominator = 2 + 0 + 1 = 3 < 10 → null
        val outcome = mockOutcome(completed = 2, cancelledByClient = 12, noShow = 1)
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.getMasterStats(user)

        assertNull(result.completionRate)
    }

    @Test
    fun `getMasterStats uses injected clock for tenure`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = MasterProfile(
            user = user,
            displayName = "Test",
            bio = "Bio",
            city = "Москва",
        )
        TestIdHelper.setId(profile, masterId)
        val createdField = MasterProfile::class.java.getDeclaredField("createdAt")
        createdField.isAccessible = true
        createdField.set(profile, Instant.parse("2025-11-29T12:00:00Z"))

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        val outcome = mockOutcome()
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val result = service.getMasterStats(user)

        assertEquals(100L, result.memberSinceDays)
    }

    @Test
    fun `getMasterStats computes growth signals and all behavioral badges`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply { bookings30dCount = 10 }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(mockOutcome(completed = 20))
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(4.8)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(12L)

        whenever(bookingRepository.countByMasterIdAndSource(masterId, BookingSource.SHARED)).thenReturn(7L)
        whenever(bookingRepository.countByMasterIdCreatedSince(eq(masterId), any())).thenReturn(4L)
        whenever(reviewRepository.countApprovedByMasterIdSince(eq(masterId), any())).thenReturn(2L)
        val autoSvc = testMasterService(profile).apply { autoConfirm = true }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(listOf(autoSvc))
        // 0 masters strictly busier this week → own rank 1 → top_of_week
        whenever(bookingRepository.countMastersBusierSince(any(), eq(4L))).thenReturn(0L)

        val result = service.getMasterStats(user)

        assertEquals(7L, result.sharedBookings)
        assertEquals(4L, result.bookingsLast7d)
        assertEquals(2L, result.reviewsLast7d)
        assertEquals(listOf("responds_fast", "frequently_booked", "top_of_week"), result.behavioralBadges)
    }

    @Test
    fun `getMasterStats omits behavioral badges when signals below thresholds`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply { bookings30dCount = 2 }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(bookingOutcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(mockOutcome())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        // no active services → not responds_fast; 0 new bookings this week → not top_of_week
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(bookingRepository.countByMasterIdCreatedSince(eq(masterId), any())).thenReturn(0L)

        val result = service.getMasterStats(user)

        assertEquals(emptyList<String>(), result.behavioralBadges)
    }

    // --- getMasterTrust ---

    @Test
    fun `getMasterTrust returns correct trust data`() {
        val profile = testMasterProfile()
        whenever(bookingRepository.countByMasterIdAndStatus(masterId, BookingStatus.COMPLETED)).thenReturn(42L)
        whenever(userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(
            userId, AuthProvider.PHONE, AccountContext.MASTER
        )).thenReturn(true)

        val result = service.getMasterTrust(profile)

        assertEquals(42L, result.completedBookings)
        assertTrue(result.hasVerifiedPhone)
        assertEquals(profile.createdAt, result.memberSince)
    }

    @Test
    fun `getMasterTrust checks phone identity with MASTER account context`() {
        val profile = testMasterProfile()
        whenever(bookingRepository.countByMasterIdAndStatus(masterId, BookingStatus.COMPLETED)).thenReturn(0L)
        whenever(userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(
            userId, AuthProvider.PHONE, AccountContext.MASTER
        )).thenReturn(false)

        val result = service.getMasterTrust(profile)

        assertFalse(result.hasVerifiedPhone)
        verify(userAuthIdentityRepository).existsByUserIdAndProviderAndAccountContext(
            userId, AuthProvider.PHONE, AccountContext.MASTER
        )
    }

    // --- Service Category ---

    @Test
    fun `addService with category HAIR saves correct category`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = CreateMasterServiceDto(title = "Haircut", price = 2000, durationMinutes = 60, category = ServiceCategory.HAIRCUTS)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer {
            val s = it.arguments[0] as MasterService
            TestIdHelper.setId(s, serviceId)
            s
        }

        val result = serviceCrudService.addService(user, dto)

        assertEquals(ServiceCategory.HAIRCUTS, result.category)
        verify(masterServiceRepository).save(argThat<MasterService> { category == ServiceCategory.HAIRCUTS })
    }

    @Test
    fun `addService without category saves null category`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = CreateMasterServiceDto(title = "Custom", price = 1000, durationMinutes = 30)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer {
            val s = it.arguments[0] as MasterService
            TestIdHelper.setId(s, serviceId)
            s
        }

        val result = serviceCrudService.addService(user, dto)

        assertNull(result.category)
    }

    @Test
    fun `updateService changes category from null to NAILS`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val ms = testMasterService(profile)
        assertNull(ms.category)
        val dto = CreateMasterServiceDto(title = "Manicure", price = 3000, durationMinutes = 90, category = ServiceCategory.MANICURE)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(ms)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        val result = serviceCrudService.updateService(user, serviceId, dto)

        assertEquals(ServiceCategory.MANICURE, result.category)
    }

    @Test
    fun `updateService changes category from HAIR to NAILS`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val ms = testMasterService(profile)
        ms.category = ServiceCategory.HAIRCUTS
        val dto = CreateMasterServiceDto(title = "Gel nails", price = 4000, durationMinutes = 120, category = ServiceCategory.MANICURE)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(ms)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        val result = serviceCrudService.updateService(user, serviceId, dto)

        assertEquals(ServiceCategory.MANICURE, result.category)
    }

    @Test
    fun `listMasters passes category to repository`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), eq("HAIRCUTS"), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        catalogService.listMasters(filters(category = ServiceCategory.HAIRCUTS))

        verify(masterProfileRepository).searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), eq("HAIRCUTS"), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `listMasters with null category passes null`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        catalogService.listMasters(filters())

        verify(masterProfileRepository).searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `MasterServiceDto from preserves category`() {
        val profile = testMasterProfile()
        val ms = testMasterService(profile)
        ms.category = ServiceCategory.MASSAGE

        val dto = MasterServiceDto.from(ms)

        assertEquals(ServiceCategory.MASSAGE, dto.category)
    }

    @Test
    fun `MasterServiceDto from maps null category to null`() {
        val profile = testMasterProfile()
        val ms = testMasterService(profile)
        assertNull(ms.category)

        val dto = MasterServiceDto.from(ms)

        assertNull(dto.category)
    }

    // --- MasterCatalogFilters validation ---

    @Test
    fun `filters priceMin negative throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(priceMin = -1)
        }
    }

    @Test
    fun `filters priceMax negative throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(priceMax = -1)
        }
    }

    @Test
    fun `filters priceMin greater than priceMax throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(priceMin = 5000, priceMax = 1000)
        }
    }

    @Test
    fun `filters minRating greater than 5 throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(minRating = 5.1)
        }
    }

    @Test
    fun `filters minRating negative throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(minRating = -0.1)
        }
    }

    @Test
    fun `filters converts priceMin and priceMax to kopecks`() {
        val f = filters(priceMin = 1000, priceMax = 3000)
        assertEquals(100000, f.priceMinKopecks)
        assertEquals(300000, f.priceMaxKopecks)
    }

    @Test
    fun `filters availableToday sets today and todayDow`() {
        val f = filters(availableToday = true)
        // fixedClock = 2026-03-09T12:00:00Z = Monday
        assertEquals(LocalDate.of(2026, 3, 9), f.today)
        assertEquals("MONDAY", f.todayDow)
        assertTrue(f.availableToday)
    }

    @Test
    fun `filters availableToday false leaves today null`() {
        val f = filters(availableToday = false)
        assertNull(f.today)
        assertNull(f.todayDow)
        assertFalse(f.availableToday)
    }

    @Test
    fun `listMasters passes priceMinKopecks to repository`() {
        whenever(masterProfileRepository.searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            eq(100000), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)).thenReturn(emptyList())

        catalogService.listMasters(filters(priceMin = 1000))

        verify(masterProfileRepository).searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            eq(100000), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `listMasters passes priceRange to repository`() {
        whenever(masterProfileRepository.searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            eq(100000), eq(300000), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)).thenReturn(emptyList())

        catalogService.listMasters(filters(priceMin = 1000, priceMax = 3000))

        verify(masterProfileRepository).searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            eq(100000), eq(300000), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `listMasters passes minRating to repository`() {
        whenever(masterProfileRepository.searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            isNull(), isNull(), eq(4.0), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)).thenReturn(emptyList())

        catalogService.listMasters(filters(minRating = 4.0))

        verify(masterProfileRepository).searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            isNull(), isNull(), eq(4.0), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `listMasters passes availableToday params to repository`() {
        val today = LocalDate.of(2026, 3, 9)
        whenever(masterProfileRepository.searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            isNull(), isNull(), isNull(), eq(true), eq(today), eq("MONDAY"), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)).thenReturn(emptyList())

        catalogService.listMasters(filters(availableToday = true))

        verify(masterProfileRepository).searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(),
            isNull(), isNull(), isNull(), eq(true), eq(today), eq("MONDAY"), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)
    }

    // --- Tiered (avito-style) mode derivation ---
    // The activation rule is the feature's on/off switch: explicit ?tiered=true
    // opt-in AND q AND category AND not-availability. Pin the 23rd argument
    // with eq() here — every other test matches it blindly via any().

    @Test
    fun `tiered flag with q and category activates tiered repository mode`() {
        catalogService.listMasters(filters(q = "окраш", category = ServiceCategory.COLORING, tiered = true))

        verify(masterProfileRepository).searchMasters(
            eq("окраш"), isNull(), isNull(), eq("DEFAULT"), eq("COLORING"),
            isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), eq(true),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `q plus category WITHOUT the explicit flag stays strict AND`() {
        catalogService.listMasters(filters(q = "окраш", category = ServiceCategory.COLORING))

        verify(masterProfileRepository).searchMasters(
            eq("окраш"), isNull(), isNull(), eq("DEFAULT"), eq("COLORING"),
            isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), eq(false),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `tiered flag without q is inert`() {
        catalogService.listMasters(filters(category = ServiceCategory.COLORING, tiered = true))

        verify(masterProfileRepository).searchMasters(
            isNull(), isNull(), isNull(), eq("DEFAULT"), eq("COLORING"),
            isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), eq(false),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `availability mode keeps Stage-1 strict even with the tiered flag`() {
        catalogService.listMasters(filters(q = "окраш", category = ServiceCategory.COLORING, availableToday = true, tiered = true))

        verify(masterProfileRepository).searchMasters(
            eq("окраш"), isNull(), isNull(), eq("DEFAULT"), eq("COLORING"),
            isNull(), isNull(), isNull(), eq(true), any(), any(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), eq(false),
            anyOrNull(), anyOrNull(),)
    }

    // --- Geo fields ---

    @Test
    fun `updateProfile with lat without lng throws IllegalArgumentException`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "X", city = "Москва", latitude = 55.75)

        assertThrows(IllegalArgumentException::class.java) {
            service.updateProfile(user, dto)
        }
    }

    @Test
    fun `updateProfile with valid lat lng saves coordinates and sets geoSource`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва",
            address = "ул. Тверская, 12",
            latitude = 55.751, longitude = 37.617,
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateProfile(user, dto)

        assertEquals(55.751, profile.latitude)
        assertEquals(37.617, profile.longitude)
        assertEquals(com.qleex.masters.enums.GeoSource.MANUAL, profile.geoSource)
        assertNotNull(profile.geoUpdatedAt)
    }

    @Test
    fun `updateProfile with null lat lng and null address clears all geo`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.latitude = 55.75
        profile.longitude = 37.61
        profile.geoSource = com.qleex.masters.enums.GeoSource.MANUAL
        profile.geoUpdatedAt = Instant.parse("2026-01-01T00:00:00Z")
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва",
            latitude = null, longitude = null, address = null,
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateProfile(user, dto)

        assertNull(profile.latitude)
        assertNull(profile.longitude)
        assertNull(profile.geoSource)
        assertNull(profile.geoUpdatedAt)
        assertNull(profile.address)
    }

    @Test
    fun `updateProfile with address set but null coordinates preserves existing coordinates`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        profile.latitude = 55.75
        profile.longitude = 37.61
        profile.geoSource = com.qleex.masters.enums.GeoSource.BROWSER
        profile.geoUpdatedAt = Instant.parse("2026-01-01T00:00:00Z")
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва",
            address = "ул. Тверская 1",
            latitude = null, longitude = null,
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateProfile(user, dto)

        assertEquals("ул. Тверская 1", profile.address)
        assertEquals(55.75, profile.latitude)
        assertEquals(37.61, profile.longitude)
        assertEquals(com.qleex.masters.enums.GeoSource.BROWSER, profile.geoSource)
    }

    // ── V3 polish fields: specialization / experience / socials ──

    private fun mockUpdateReads(profile: MasterProfile) {
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
    }

    @Test
    fun `updateProfile saves valid specialization tags and workingSince`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        mockUpdateReads(profile)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва",
            tags = listOf("manicure", "gel_polish"), workingSince = 2020,
        )

        service.updateProfile(user, dto)

        assertEquals(listOf("manicure", "gel_polish"), profile.specializationTags)
        assertEquals(2020, profile.workingSince)
    }

    @Test
    fun `updateProfile with unknown specialization tag throws`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва", tags = listOf("manicure", "not_a_real_tag"),
        )
        assertThrows(IllegalArgumentException::class.java) { service.updateProfile(user, dto) }
    }

    @Test
    fun `updateProfile with more than 12 tags throws`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва", tags = List(13) { "manicure" },
        )
        assertThrows(IllegalArgumentException::class.java) { service.updateProfile(user, dto) }
    }

    @Test
    fun `updateProfile with future workingSince throws`() {
        val user = testUser(id = userId, role = Role.MASTER)
        // fixedClock is 2026 → 2030 is in the future.
        val dto = UpsertMasterProfileDto(displayName = "X", city = "Москва", workingSince = 2030)
        assertThrows(IllegalArgumentException::class.java) { service.updateProfile(user, dto) }
    }

    @Test
    fun `updateProfile normalizes social handles and prepends https to scheme-less website`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        mockUpdateReads(profile)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва",
            socialVk = "@anna.nails", socialTelegram = "anna_tg", website = "anna.example.com",
        )

        service.updateProfile(user, dto)

        assertEquals("anna.nails", profile.socialVk)
        assertEquals("anna_tg", profile.socialTelegram)
        assertEquals("https://anna.example.com", profile.website)
    }

    @Test
    fun `updateProfile keeps an explicit https website unchanged`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        mockUpdateReads(profile)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва", website = "https://anna.example.com/portfolio",
        )

        service.updateProfile(user, dto)

        assertEquals("https://anna.example.com/portfolio", profile.website)
    }

    @Test
    fun `updateProfile rejects a javascript website`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        mockUpdateReads(profile)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва", website = "javascript:alert(1)",
        )
        assertThrows(IllegalArgumentException::class.java) { service.updateProfile(user, dto) }
    }

    @Test
    fun `updateProfile rejects a social handle with illegal characters`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        mockUpdateReads(profile)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва", socialVk = "anna/../evil",
        )
        assertThrows(IllegalArgumentException::class.java) { service.updateProfile(user, dto) }
    }

    @Test
    fun `updateProfile clears polish fields when sent blank or empty`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            socialVk = "old"
            socialTelegram = "old_tg"
            website = "https://old.example.com"
            specializationTags = listOf("manicure")
        }
        mockUpdateReads(profile)
        val dto = UpsertMasterProfileDto(
            displayName = "X", city = "Москва",
            socialVk = "", socialTelegram = "", website = "", tags = emptyList(),
        )

        service.updateProfile(user, dto)

        assertNull(profile.socialVk)
        assertNull(profile.socialTelegram)
        assertNull(profile.website)
        assertNull(profile.specializationTags)
    }

    @Test
    fun `createProfile with lat lng and geoSource BROWSER saves correctly`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(
            displayName = "Geo Master", city = "Москва",
            address = "ул. Тверская, 12",
            latitude = 55.751, longitude = 37.617,
            geoSource = com.qleex.masters.enums.GeoSource.BROWSER,
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            TestIdHelper.setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        val result = service.createProfile(user, dto)

        assertEquals(55.751, result.latitude)
        assertEquals(37.617, result.longitude)
        verify(masterProfileRepository, atLeast(1)).save(argThat<MasterProfile> {
            this.geoSource == com.qleex.masters.enums.GeoSource.BROWSER && this.geoUpdatedAt != null
        })
    }

    // --- Geo search / filters ---

    @Test
    fun `filters lat without lng throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(latitude = 55.75)
        }
    }

    @Test
    fun `filters radiusKm over 100 throws BusinessRuleException`() {
        assertThrows(BusinessRuleException::class.java) {
            filters(latitude = 55.75, longitude = 37.61, radiusKm = 150)
        }
    }

    @Test
    fun `filters sort DISTANCE without lat lng normalizes to DEFAULT`() {
        val f = filters(sort = MasterSort.DISTANCE)
        assertEquals(MasterSort.DEFAULT, f.sort)
    }

    @Test
    fun `listMasters without geo returns all masters backward compatible`() {
        val projection = mockProjection()
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = catalogService.listMasters(filters())

        assertEquals(1, result.size)
        assertNull(result[0].distanceKm)
    }

    @Test
    fun `metersToKm returns null when null`() {
        assertNull(MasterProfileSummaryDto.metersToKm(null))
    }

    @Test
    fun `metersToKm converts 1534 meters to 1_5 km`() {
        assertEquals(1.5, MasterProfileSummaryDto.metersToKm(1534.0))
    }

    @Test
    fun `metersToKm converts 850 meters to 0_9 km`() {
        assertEquals(0.9, MasterProfileSummaryDto.metersToKm(850.0))
    }

    @Test
    fun `metersToKm converts 250 meters to 0_3 km`() {
        assertEquals(0.3, MasterProfileSummaryDto.metersToKm(250.0))
    }

    @Test
    fun `listMasters passes geo params to repository`() {
        whenever(masterProfileRepository.searchMasters(
            isNull(), isNull(), isNull(), eq("DISTANCE"), isNull(),
            isNull(), isNull(), isNull(), eq(false), isNull(), isNull(),
            eq(55.75), eq(37.61), eq(10000), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)).thenReturn(emptyList())

        catalogService.listMasters(filters(latitude = 55.75, longitude = 37.61, sort = MasterSort.DISTANCE))

        verify(masterProfileRepository).searchMasters(
            isNull(), isNull(), isNull(), eq("DISTANCE"), isNull(),
            isNull(), isNull(), isNull(), eq(false), isNull(), isNull(),
            eq(55.75), eq(37.61), eq(10000), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)
    }

    @Test
    fun `listMasters with distanceMeters projection maps to distanceKm`() {
        val projection = mockProjection(distanceMeters = 1534.0)
        whenever(masterProfileRepository.searchMasters(
            isNull(), isNull(), isNull(), eq("DISTANCE"), isNull(),
            isNull(), isNull(), isNull(), eq(false), isNull(), isNull(),
            eq(55.75), eq(37.61), eq(5000), isNull(), isNull(), isNull(), isNull(), any(), any(),
            any(), anyOrNull(), any(),
            anyOrNull(), anyOrNull(),)).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = catalogService.listMasters(filters(latitude = 55.75, longitude = 37.61, radiusKm = 5, sort = MasterSort.DISTANCE))

        assertEquals(1, result.size)
        assertEquals(1.5, result[0].distanceKm)
    }

    // ── V23 master-profile moderation ────────────────────────────────────────

    /** A MasterProfileService whose moderation flag is ON (new profiles → PENDING). */
    private fun serviceWithModerationOn(): MasterProfileService = MasterProfileService(
        masterProfileRepository, masterServiceRepository, masterScheduleRepository,
        masterPortfolioPhotoRepository, serviceVariantRepository, reviewRepository,
        slugService, slugHistoryRepository, bookingRepository, userAuthIdentityRepository,
        userRepository, intakeFormRepository, bookingOutcomeAggregator,
        mock<com.qleex.salons.repository.SalonRepository>(),
        com.qleex.common.config.CommissionProperties(promoDays = 90),
        com.qleex.masters.MasterModerationFeatureFlag(com.qleex.masters.MasterModerationProperties(enabled = true)),
        mock<com.qleex.location.AddressGeocodingService>(),
        fixedClock,
    )

    @Test
    fun `createProfile starts as DRAFT when moderation is enabled (off the queue, not yet submitted)`() {
        mockCreateRepos()
        val user = testUser(id = userId, role = Role.MASTER, accountContext = AccountContext.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "New Master", city = "Москва")

        serviceWithModerationOn().createProfile(user, dto)

        // No services/schedule on create → DRAFT, submittedAt still null (auto-submits later when ready).
        verify(masterProfileRepository, atLeastOnce()).save(
            org.mockito.kotlin.argThat<MasterProfile> {
                moderationStatus == com.qleex.masters.enums.MasterModerationStatus.DRAFT && submittedAt == null
            },
        )
    }

    @Test
    fun `createProfile auto-approves when moderation is disabled`() {
        mockCreateRepos()
        val user = testUser(id = userId, role = Role.MASTER, accountContext = AccountContext.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "New Master", city = "Москва")

        // The class-level `service` is built with the flag OFF.
        service.createProfile(user, dto)

        verify(masterProfileRepository, atLeastOnce()).save(
            org.mockito.kotlin.argThat<MasterProfile> {
                moderationStatus == com.qleex.masters.enums.MasterModerationStatus.APPROVED
            },
        )
    }

    @Test
    fun `updateProfile auto-resubmits a REJECTED profile back to PENDING`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.REJECTED
            moderationReasonCategory = com.qleex.masters.enums.ModerationRejectionCategory.PHOTO_QUALITY
            moderationReasonNote = "blurry"
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateProfile(user, UpsertMasterProfileDto(displayName = "Fixed", city = "Москва"))

        assertEquals(com.qleex.masters.enums.MasterModerationStatus.PENDING, profile.moderationStatus)
        assertNull(profile.moderationReasonCategory)
        assertNull(profile.moderationReasonNote)
        assertNotNull(profile.submittedAt)
    }

    @Test
    fun `updateProfile is refused (409) for a BLOCKED profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.BLOCKED
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        assertThrows(BusinessRuleException::class.java) {
            service.updateProfile(user, UpsertMasterProfileDto(displayName = "X", city = "Москва"))
        }
    }

    @Test
    fun `updateProfile keeps an APPROVED profile APPROVED (no re-moderation)`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.APPROVED
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        service.updateProfile(user, UpsertMasterProfileDto(displayName = "Edited", city = "Москва"))

        assertEquals(com.qleex.masters.enums.MasterModerationStatus.APPROVED, profile.moderationStatus)
    }

    @Test
    fun `getMasterProfile is 404 for a PENDING profile (negative visibility - detail)`() {
        val profile = testMasterProfile().apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING
        }
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))

        assertThrows(NotFoundException::class.java) { catalogService.getMasterProfile(masterId) }
    }

    @Test
    fun `getBySlug is 404 for a REJECTED profile (negative visibility - slug)`() {
        val profile = testMasterProfile().apply {
            slug = "rejected-master"
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.REJECTED
        }
        whenever(masterProfileRepository.findBySlug("rejected-master")).thenReturn(profile)

        assertThrows(NotFoundException::class.java) { catalogService.getBySlug("rejected-master") }
    }

    @Test
    fun `getMasterProfileEntity is 404 for a BLOCKED profile (negative visibility - by-id)`() {
        val profile = testMasterProfile().apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.BLOCKED
        }
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))

        assertThrows(NotFoundException::class.java) { service.getMasterProfileEntity(masterId) }
    }

    @Test
    fun `countActiveMastersInCity counts only APPROVED masters with ACTIVE accounts (negative visibility - count)`() {
        whenever(
            masterProfileRepository.countByIsActiveTrueAndCityIgnoreCaseAndModerationStatusAndUser_Status(
                eq("Moscow"),
                eq(com.qleex.masters.enums.MasterModerationStatus.APPROVED),
                eq(com.qleex.users.enums.UserStatus.ACTIVE),
            ),
        ).thenReturn(7L)

        val count = catalogService.countActiveMastersInCity("Moscow")

        assertEquals(7L, count)
        // The public count MUST gate on APPROVED + ACTIVE account — a PENDING/REJECTED/
        // BLOCKED/PAUSED master or a banned/suspended account must never inflate the count.
        verify(masterProfileRepository).countByIsActiveTrueAndCityIgnoreCaseAndModerationStatusAndUser_Status(
            eq("Moscow"),
            eq(com.qleex.masters.enums.MasterModerationStatus.APPROVED),
            eq(com.qleex.users.enums.UserStatus.ACTIVE),
        )
    }

    @Test
    fun `refreshCatalogCount gauge counts only APPROVED masters with ACTIVE accounts (negative visibility - list)`() {
        whenever(
            masterProfileRepository.countByIsActiveTrueAndModerationStatusAndUser_Status(
                eq(com.qleex.masters.enums.MasterModerationStatus.APPROVED),
                eq(com.qleex.users.enums.UserStatus.ACTIVE),
            ),
        ).thenReturn(3L)

        // requireTaxDeclaration defaults false in the test-wired catalogService,
        // so this hits the plain APPROVED-only count branch.
        catalogService.refreshCatalogCount()

        verify(masterProfileRepository).countByIsActiveTrueAndModerationStatusAndUser_Status(
            eq(com.qleex.masters.enums.MasterModerationStatus.APPROVED),
            eq(com.qleex.users.enums.UserStatus.ACTIVE),
        )
    }

    @Test
    fun `public master DTO omits moderation fields while private getMyProfile includes them`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            slug = "anna"
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING
            submittedAt = fixedClock.instant()
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        // Private path (own cabinet): moderation status visible.
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        val privateDto = service.getMyProfile(user)
        assertEquals("PENDING", privateDto.moderationStatus)

        // Public path: a non-APPROVED profile 404s, but to assert the masking we
        // approve it and request the public (generalized) view via getBySlug, which
        // passes a non-null locationOverride for a GENERALIZED individual.
        profile.moderationStatus = com.qleex.masters.enums.MasterModerationStatus.APPROVED
        profile.precisionLevel = com.qleex.masters.enums.PrecisionLevel.GENERALIZED
        profile.latitude = 55.75
        profile.longitude = 37.61
        whenever(masterProfileRepository.findBySlug("anna")).thenReturn(profile)
        val result = catalogService.getBySlug("anna")
        assertTrue(result is MasterCatalogService.SlugLookupResult.Found)
        val publicDto = (result as MasterCatalogService.SlugLookupResult.Found).dto
        assertNull(publicDto.moderationStatus)
        assertNull(publicDto.moderationReasonCategory)
        assertNull(publicDto.moderationReasonNote)
    }

    @Test
    fun `getMyProfile exposes account status and restriction reason for a suspended master`() {
        val restrictionService: com.qleex.trust.RestrictionService = mock()
        val svc = MasterProfileService(
            masterProfileRepository, masterServiceRepository, masterScheduleRepository, masterPortfolioPhotoRepository,
            serviceVariantRepository, reviewRepository, slugService, slugHistoryRepository, bookingRepository,
            userAuthIdentityRepository, userRepository, intakeFormRepository, bookingOutcomeAggregator,
            mock<com.qleex.salons.repository.SalonRepository>(),
            com.qleex.common.config.CommissionProperties(promoDays = 90),
            com.qleex.masters.MasterModerationFeatureFlag(com.qleex.masters.MasterModerationProperties(enabled = false)),
            addressGeocodingService, fixedClock,
            com.qleex.masters.MasterVisibilityPolicy(MasterCatalogProperties()),
            restrictionService,
        )
        val suspended = testUser(id = userId, role = Role.MASTER, status = com.qleex.users.enums.UserStatus.SUSPENDED)
        val profile = testMasterProfile(suspended)
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(
            restrictionService.activeRestrictionReason(
                eq(userId), eq(com.qleex.users.enums.UserStatus.SUSPENDED),
            ),
        ).thenReturn("spam reports")

        val dto = svc.getMyProfile(suspended)

        assertEquals("SUSPENDED", dto.accountStatus)
        assertEquals("spam reports", dto.accountRestrictionReason)
    }

    @Test
    fun `getMyProfile surfaces PAUSED moderation status and reason to the master`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user).apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PAUSED
            moderationReasonNote = "temporary hide"
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        val dto = service.getMyProfile(user)

        assertEquals("PAUSED", dto.moderationStatus)
        assertEquals("temporary hide", dto.moderationReasonNote)
    }

    // --- «Шаг записи» (slotStepMinutes) ---------------------------------------

    @Test
    fun `updateProfile writes slotStepMinutes and preserves it when the field is omitted`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        assertEquals(15, profile.slotStepMinutes, "default step must stay the legacy 15-minute grid")

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0L)

        val set60 = service.updateProfile(
            user,
            UpsertMasterProfileDto(displayName = "Test Master", city = "Москва", slotStepMinutes = 60),
        )
        assertEquals(60, profile.slotStepMinutes)
        assertEquals(60, set60.slotStepMinutes, "the master's own profile DTO must expose the step")

        // Preserve-on-omit: a partial PUT without the field must not reset the master's cadence.
        service.updateProfile(user, UpsertMasterProfileDto(displayName = "Test Master", city = "Москва"))
        assertEquals(60, profile.slotStepMinutes)
    }

    @Test
    fun `slotStepMinutes is rejected at the validation layer unless it is one of 5-10-15-20-30-60`() {
        jakarta.validation.Validation.buildDefaultValidatorFactory().use { factory ->
            val validator = factory.validator
            // validateValue (not validate) so the probe stays scoped to this one property —
            // the DTO's avatarUrl constraint needs a Spring-injected validator.
            fun violations(step: Int?) =
                validator.validateValue(UpsertMasterProfileDto::class.java, "slotStepMinutes", step)

            // Allowed set + omitted (null → preserve-on-omit) pass.
            for (ok in listOf(null, 5, 10, 15, 20, 30, 60)) {
                assertTrue(violations(ok).isEmpty(), "step $ok must be accepted")
            }
            // Out-of-range / off-grid values are rejected.
            for (bad in listOf(0, -15, 7, 45, 90, 1440)) {
                assertFalse(violations(bad).isEmpty(), "step $bad must be rejected by @ValidSlotStep")
            }
        }
    }
}
