package com.qleex.masters

import com.qleex.bookings.BookingReadEnrichmentService
import com.qleex.bookings.BookingService
import com.qleex.bookings.ServiceBundleResolver
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateServiceVariantDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.ServiceVariant
import com.qleex.masters.repository.*
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.PaymentService
import com.qleex.promo.PromoCodeService
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class ServiceVariantTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var serviceVariantRepository: ServiceVariantRepository

    @Mock lateinit var reviewRepository: com.qleex.reviews.repository.ReviewRepository

    @Mock lateinit var outboxService: com.qleex.common.outbox.OutboxService

    @Mock lateinit var storageService: com.qleex.storage.StorageService

    @Mock lateinit var slugService: SlugService

    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService

    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository

    @Mock lateinit var nextSlotService: com.qleex.bookings.NextSlotService

    @Mock lateinit var bookingServiceItemRepository: BookingServiceItemRepository

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var paymentCreationService: PaymentCreationService

    @Mock lateinit var paymentQueryService: PaymentQueryService

    @Mock lateinit var promoCodeService: PromoCodeService

    @Mock lateinit var auditService: com.qleex.audit.AuditService

    @Mock lateinit var waitlistService: com.qleex.waitlist.WaitlistService

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository

    @Mock lateinit var systemCancellationService: com.qleex.bookings.SystemBookingCancellationService

    @Mock lateinit var recurringBookingRepository: com.qleex.bookings.recurring.repository.RecurringBookingRepository

    @Mock lateinit var bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator

    private lateinit var profileService: MasterProfileService
    private lateinit var serviceCrudService: MasterServiceCrudService
    private lateinit var bundleResolver: ServiceBundleResolver
    private lateinit var bookingService: BookingService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val variantId1 = UUID.fromString("00000000-0000-0000-0000-000000000031")
    private val variantId2 = UUID.fromString("00000000-0000-0000-0000-000000000032")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val p = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(p, masterId)
        return p
    }

    private fun testService(id: UUID = serviceId, name: String = "Haircut", priceKopecks: Long = 200000L, durationMinutes: Int = 60): MasterService {
        val ms = MasterService(master = testMasterProfile(), name = name, priceKopecks = priceKopecks, durationMinutes = durationMinutes)
        setId(ms, id)
        return ms
    }

    private fun testVariant(id: UUID, service: MasterService, name: String, priceKopecks: Long, durationMinutes: Int, sortOrder: Int = 0): ServiceVariant {
        val v = ServiceVariant(service = service, name = name, priceKopecks = priceKopecks, durationMinutes = durationMinutes, sortOrder = sortOrder)
        setId(v, id)
        return v
    }

    @BeforeEach
    fun setUp() {
        lenient().whenever(serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())

        profileService = MasterProfileService(
            masterProfileRepository, masterServiceRepository, masterScheduleRepository,
            masterPortfolioPhotoRepository,
            serviceVariantRepository,
            reviewRepository,
            slugService, slugHistoryRepository, bookingRepository,
            userAuthIdentityRepository, mock<com.qleex.users.repository.UserRepository>(), intakeFormRepository,
            bookingOutcomeAggregator,
            mock<com.qleex.salons.repository.SalonRepository>(),
            com.qleex.common.config.CommissionProperties(),
            com.qleex.masters.MasterModerationFeatureFlag(com.qleex.masters.MasterModerationProperties(enabled = false)),
            mock<com.qleex.location.AddressGeocodingService>(),
            fixedClock,
        )

        serviceCrudService = MasterServiceCrudService(
            masterServiceRepository, serviceVariantRepository,
            masterPortfolioPhotoRepository,
            bookingRepository, recurringBookingService,
            systemCancellationService, profileService, fixedClock,
        )

        bundleResolver = ServiceBundleResolver(masterServiceRepository, serviceVariantRepository)

        val chatPolicy = com.qleex.chat.BookingChatPolicy()
        val pfp = PaymentFlowProperties(enabled = true, fullCardEnabled = true)
        val pff = com.qleex.payments.PaymentsFeatureFlag(pfp)
        bookingService = BookingService(
            bookingRepository, masterProfileRepository, masterServiceRepository,
            outboxService, paymentCreationService,
            promoCodeService, recurringBookingService,
            bundleResolver,
            waitlistService, bookingFundingResolver = mock(),
            giftCardService = mock(), giftCardUsageRepository = mock(), packageService = mock(),
            paymentFlowProperties = pfp, paymentsFlag = pff, slotAvailabilityService = mock(),
            bookingIntentService = mock(),
            BookingReadEnrichmentService(reviewRepository, mock(), mock(), mock(), mock(), chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository, bookingRepository, fixedClock),
            salonMasterRepository = mock(),
            emailVerificationGuard = mock(),
            SimpleMeterRegistry(), fixedClock,
        )

        lenient().whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
        lenient().whenever(paymentQueryService.findByBookingId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countApprovedByMasterId(any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
        lenient().whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(any())).thenReturn(emptyList())
        lenient().whenever(bookingServiceItemRepository.findAllByBookingIdInOrderBySortOrder(any())).thenReturn(emptyList())
    }

    // ── Variant CRUD ─────────────────────────────────────────────────────

    @Test
    fun `createVariant_success`() {
        val profile = testMasterProfile()
        val svc = testService()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.countByServiceIdAndIsActiveTrue(serviceId)).thenReturn(0L)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(emptyList())
        whenever(serviceVariantRepository.save(any<ServiceVariant>())).thenAnswer {
            val v = it.arguments[0] as ServiceVariant
            setId(v, variantId1)
            v
        }

        val dto = CreateServiceVariantDto(name = "Short hair", price = 1500, durationMinutes = 30)
        val result = serviceCrudService.createVariant(masterUser, serviceId, dto)

        assertEquals("Short hair", result.name)
        assertEquals(1500, result.price)
        assertEquals(30, result.durationMinutes)
    }

    @Test
    fun `createVariant_maxTen`() {
        val profile = testMasterProfile()
        val svc = testService()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.countByServiceIdAndIsActiveTrue(serviceId)).thenReturn(10L)

        val dto = CreateServiceVariantDto(name = "Extra", price = 2000, durationMinutes = 45)
        val ex = assertThrows(BusinessRuleException::class.java) {
            serviceCrudService.createVariant(masterUser, serviceId, dto)
        }
        assertTrue(ex.message!!.contains("10"))
    }

    @Test
    fun `createVariant_duplicateName`() {
        val profile = testMasterProfile()
        val svc = testService()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.countByServiceIdAndIsActiveTrue(serviceId)).thenReturn(1L)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(emptyList())
        whenever(serviceVariantRepository.save(any<ServiceVariant>()))
            .thenThrow(org.springframework.dao.DataIntegrityViolationException("unique constraint"))

        val dto = CreateServiceVariantDto(name = "Short hair", price = 1500, durationMinutes = 30)
        val ex = assertThrows(BusinessRuleException::class.java) {
            serviceCrudService.createVariant(masterUser, serviceId, dto)
        }
        assertTrue(ex.message!!.contains("уже существует"))
    }

    @Test
    fun `createVariant_reuseSoftDeletedName`() {
        val profile = testMasterProfile()
        val svc = testService()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.countByServiceIdAndIsActiveTrue(serviceId)).thenReturn(0L)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(emptyList())
        // No DataIntegrityViolation = name was soft-deleted so unique index doesn't block
        whenever(serviceVariantRepository.save(any<ServiceVariant>())).thenAnswer {
            val v = it.arguments[0] as ServiceVariant
            setId(v, variantId1)
            v
        }

        val dto = CreateServiceVariantDto(name = "Deleted Name Reused", price = 1000, durationMinutes = 20)
        val result = serviceCrudService.createVariant(masterUser, serviceId, dto)
        assertEquals("Deleted Name Reused", result.name)
    }

    @Test
    fun `updateVariant_success`() {
        val profile = testMasterProfile()
        val svc = testService()
        val variant = testVariant(variantId1, svc, "Old Name", 150000, 30)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByIdAndServiceId(variantId1, serviceId)).thenReturn(variant)
        whenever(serviceVariantRepository.save(any<ServiceVariant>())).thenAnswer { it.arguments[0] }

        val dto = CreateServiceVariantDto(name = "New Name", price = 2000, durationMinutes = 45)
        val result = serviceCrudService.updateVariant(masterUser, serviceId, variantId1, dto)

        assertEquals("New Name", result.name)
        assertEquals(2000, result.price)
        assertEquals(45, result.durationMinutes)
    }

    @Test
    fun `deleteVariant_softDelete`() {
        val profile = testMasterProfile()
        val svc = testService()
        val variant = testVariant(variantId1, svc, "Name", 150000, 30)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByIdAndServiceId(variantId1, serviceId)).thenReturn(variant)
        whenever(serviceVariantRepository.save(any<ServiceVariant>())).thenAnswer { it.arguments[0] }

        serviceCrudService.deleteVariant(masterUser, serviceId, variantId1)

        assertFalse(variant.isActive)
    }

    @Test
    fun `deleteService_cascadesVariants`() {
        val profile = testMasterProfile()
        val svc = testService()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.existsByMasterIdAndIsActiveTrue(masterId)).thenReturn(false)
        whenever(masterScheduleRepository.existsByMasterId(masterId)).thenReturn(false)
        whenever(masterPortfolioPhotoRepository.existsByMasterId(masterId)).thenReturn(false)

        serviceCrudService.deleteService(masterUser, serviceId)

        verify(serviceVariantRepository).deactivateAllByServiceId(serviceId)
    }

    @Test
    fun `allVariantsDeleted_simpleServiceMode`() {
        // When no active variants, resolver uses base service price/duration
        val svc = testService()
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(emptyList())

        val bundle = bundleResolver.resolve(serviceId, null, masterId)

        assertNull(bundle.resolvedItems.first().variant)
        assertEquals(200000, bundle.resolvedItems.first().effectivePriceKopecks)
        assertEquals(60, bundle.resolvedItems.first().effectiveDurationMinutes)
    }

    // ── Booking + Variant ─────────────────────────────────────────────────

    @Test
    fun `booking_withVariant_snapshotsCorrectly`() {
        val svc = testService()
        val variant = testVariant(variantId1, svc, "Short", 150000, 30)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(variant))

        val bundle = bundleResolver.resolve(serviceId, null, masterId, variantId = variantId1)

        val resolved = bundle.resolvedItems.first()
        assertNotNull(resolved.variant)
        assertEquals("Short", resolved.variant!!.name)
        assertEquals(150000, resolved.effectivePriceKopecks)
        assertEquals(30, resolved.effectiveDurationMinutes)
    }

    @Test
    fun `booking_variantRequired_missingVariantThrows`() {
        val svc = testService()
        val variant = testVariant(variantId1, svc, "Short", 150000, 30)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(variant))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bundleResolver.resolve(serviceId, null, masterId)
        }
        assertTrue(ex.message!!.contains("Выберите вариант"))
    }

    @Test
    fun `booking_noVariants_variantIdThrows`() {
        val svc = testService()
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(emptyList())

        val ex = assertThrows(BusinessRuleException::class.java) {
            bundleResolver.resolve(serviceId, null, masterId, variantId = variantId1)
        }
        assertTrue(ex.message!!.contains("нет вариантов"))
    }

    @Test
    fun `booking_wrongServiceVariant`() {
        val svc = testService()
        val otherVariant = testVariant(variantId2, svc, "Other", 300000, 90)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        // variantId1 is not in the active list
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(otherVariant))

        val ex = assertThrows(NotFoundException::class.java) {
            bundleResolver.resolve(serviceId, null, masterId, variantId = variantId1)
        }
        assertTrue(ex.message!!.contains("Вариант не найден"))
    }

    @Test
    fun `booking_inactiveVariant`() {
        val svc = testService()
        // Active list does not include variantId1 because it's been deactivated
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(emptyList())

        // Service has no active variants -> using variantId should fail with "no variants"
        val ex = assertThrows(BusinessRuleException::class.java) {
            bundleResolver.resolve(serviceId, null, masterId, variantId = variantId1)
        }
        assertTrue(ex.message!!.contains("нет вариантов"))
    }

    @Test
    fun `multiService_withVariants`() {
        val serviceId2 = UUID.fromString("00000000-0000-0000-0000-000000000021")
        val svc1 = testService(serviceId, "Haircut", 200000, 60)
        val svc2 = testService(serviceId2, "Coloring", 500000, 120)
        val v1 = testVariant(variantId1, svc1, "Short", 150000, 30)
        val v2 = testVariant(variantId2, svc2, "Root only", 300000, 60)

        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc1)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId2, masterId)).thenReturn(svc2)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(v1))
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId2)).thenReturn(listOf(v2))

        val bundle = bundleResolver.resolve(
            serviceId, listOf(serviceId2), masterId,
            variantId = variantId1, additionalVariantIds = listOf(variantId2),
        )

        assertEquals(2, bundle.resolvedItems.size)
        assertEquals(150000, bundle.resolvedItems[0].effectivePriceKopecks)
        assertEquals(30, bundle.resolvedItems[0].effectiveDurationMinutes)
        assertEquals(300000, bundle.resolvedItems[1].effectivePriceKopecks)
        assertEquals(60, bundle.resolvedItems[1].effectiveDurationMinutes)
        assertEquals(450000, bundle.totalPriceKopecks)
        assertEquals(90 * 60L, bundle.totalDurationSeconds)
    }

    // ── Slot API ─────────────────────────────────────────────────────────

    @Test
    fun `slotApi_variantDuration`() {
        val svc = testService()
        val variant = testVariant(variantId1, svc, "Short", 150000, 30)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(variant))

        val bundle = bundleResolver.resolveForSlots(listOf(serviceId), masterId, variantId = variantId1)

        assertEquals(30 * 60L, bundle.totalDurationSeconds)
    }

    @Test
    fun `slotApi_maxDurationFallback`() {
        val svc = testService()
        val v1 = testVariant(variantId1, svc, "Short", 150000, 30)
        val v2 = testVariant(variantId2, svc, "Long", 300000, 90)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(v1, v2))

        val bundle = bundleResolver.resolveForSlots(listOf(serviceId), masterId)

        // No variantId -> use max duration among active variants = 90 min
        assertEquals(90 * 60L, bundle.totalDurationSeconds)
    }

    @Test
    fun `promo_appliesToVariantPrice`() {
        val svc = testService()
        val variant = testVariant(variantId1, svc, "Short", 150000, 30)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId)).thenReturn(listOf(variant))

        val bundle = bundleResolver.resolve(serviceId, null, masterId, variantId = variantId1)

        // The totalPriceKopecks should reflect the variant price, not the base service price
        assertEquals(150000, bundle.totalPriceKopecks)
    }

    @Test
    fun `parallelArraysMismatch`() {
        val serviceId2 = UUID.fromString("00000000-0000-0000-0000-000000000021")
        val svc = testService()
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)

        // additionalServiceIds has 1 element, additionalVariantIds has 2 — must throw
        val ex = assertThrows(BusinessRuleException::class.java) {
            bundleResolver.resolve(
                serviceId, listOf(serviceId2), masterId,
                variantId = null, additionalVariantIds = listOf(variantId1, variantId2),
            )
        }
        assertTrue(ex.message!!.contains("должна совпадать"))
    }
}
