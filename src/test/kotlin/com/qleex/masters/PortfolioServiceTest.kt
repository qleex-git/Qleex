package com.qleex.masters

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.dto.AddPortfolioPhotoDto
import com.qleex.masters.dto.UpdatePortfolioPhotoDto
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.enums.Role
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
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PortfolioServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var masterScheduleExceptionRepository: com.qleex.masters.repository.MasterScheduleExceptionRepository

    @Mock lateinit var serviceVariantRepository: com.qleex.masters.repository.ServiceVariantRepository

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var storageService: StorageService

    @Mock lateinit var slugService: SlugService

    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var nextSlotService: com.qleex.bookings.NextSlotService

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var systemCancellationService: com.qleex.bookings.SystemBookingCancellationService

    @Mock lateinit var recurringBookingRepository: com.qleex.bookings.recurring.repository.RecurringBookingRepository

    @Mock lateinit var bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator

    private lateinit var profileService: MasterProfileService
    private lateinit var service: MasterPortfolioService
    private lateinit var serviceCrudService: MasterServiceCrudService
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-09T12:00:00Z"), ZoneOffset.UTC)

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val photoId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            displayName = "Test Master",
            bio = "Bio text",
            city = "Moscow",
        )
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(
            master = master,
            name = "Haircut",
            priceKopecks = 200000,
            durationMinutes = 60,
        )
        setId(ms, serviceId)
        return ms
    }

    @BeforeEach
    fun setUp() {
        whenever(slugService.generateSlug(any())).thenReturn("generated-slug")
        whenever(serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        profileService = MasterProfileService(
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
            mock<com.qleex.users.repository.UserRepository>(),
            intakeFormRepository,
            bookingOutcomeAggregator,
            mock<com.qleex.salons.repository.SalonRepository>(),
            com.qleex.common.config.CommissionProperties(),
            com.qleex.masters.MasterModerationFeatureFlag(com.qleex.masters.MasterModerationProperties(enabled = false)),
            mock<com.qleex.location.AddressGeocodingService>(),
            fixedClock,
        )
        service = MasterPortfolioService(
            masterPortfolioPhotoRepository,
            masterServiceRepository,
            masterProfileRepository,
            outboxService,
            storageService,
            com.qleex.storage.NoopCdnPurgeClient(),
            profileService,
            // M11 — magic-bytes validator. Stub no-op for the existing
            // happy-path test fixtures; dedicated validator tests live in
            // S3ImageMagicBytesValidatorTest.
            mock<com.qleex.storage.S3ImageMagicBytesValidator>(),
        )
        serviceCrudService = MasterServiceCrudService(
            masterServiceRepository, serviceVariantRepository, masterPortfolioPhotoRepository,
            bookingRepository, recurringBookingService,
            systemCancellationService, profileService, fixedClock,
        )
    }

    @Test
    fun `addPhotoWithServiceId success`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile()
        val masterService = testMasterService(profile)

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(5)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterService)
        whenever(masterPortfolioPhotoRepository.save(any<MasterPortfolioPhoto>())).thenAnswer {
            val p = it.arguments[0] as MasterPortfolioPhoto
            setId(p, photoId)
            p
        }

        val dto = AddPortfolioPhotoDto(url = "https://example.com/img.jpg", serviceId = serviceId)
        val result = service.addPortfolioPhoto(user, dto)

        assertEquals(photoId, result.id)
        assertEquals(serviceId, result.serviceId)
        assertEquals("Haircut", result.serviceTitle)
    }

    @Test
    fun `addPhotoWithServiceId wrongService rejected`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile()

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(5)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(null)

        val dto = AddPortfolioPhotoDto(url = "https://example.com/img.jpg", serviceId = serviceId)

        assertThrows(NotFoundException::class.java) {
            service.addPortfolioPhoto(user, dto)
        }
    }

    @Test
    fun `addPhotoWithServiceId inactiveService rejected`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile()
        val masterService = testMasterService(profile)
        masterService.isActive = false

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(5)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterService)

        val dto = AddPortfolioPhotoDto(url = "https://example.com/img.jpg", serviceId = serviceId)

        assertThrows(BusinessRuleException::class.java) {
            service.addPortfolioPhoto(user, dto)
        }
    }

    @Test
    fun `updatePhotoServiceLink`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile()
        val masterService = testMasterService(profile)
        val photo = MasterPortfolioPhoto(
            master = profile,
            url = "https://example.com/img.jpg",
        )
        setId(photo, photoId)

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(photo)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterService)
        whenever(masterPortfolioPhotoRepository.save(any<MasterPortfolioPhoto>())).thenAnswer { it.arguments[0] }

        val result = service.updatePortfolioPhoto(user, photoId, UpdatePortfolioPhotoDto(serviceId = serviceId))

        assertEquals(serviceId, result.serviceId)
        assertEquals("Haircut", result.serviceTitle)
    }

    @Test
    fun `deleteService unlinksPhotos`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile()
        val masterService = testMasterService(profile)

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterService)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(true)
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(true)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }

        serviceCrudService.deleteService(user, serviceId)

        verify(masterPortfolioPhotoRepository).unlinkByServiceId(serviceId)
    }
}
