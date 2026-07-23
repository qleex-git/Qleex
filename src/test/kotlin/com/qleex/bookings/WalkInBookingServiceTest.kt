package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.auth.registration.RegistrationService
import com.qleex.bookings.dto.WalkInBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.StubClaimProperties
import com.qleex.clientnotes.StubContactProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.MasterProfileType
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WalkInBookingServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository
    @Mock lateinit var salonMasterRepository: com.qleex.salons.repository.SalonMasterRepository
    @Mock lateinit var salonResourceRepository: com.qleex.salons.repository.SalonResourceRepository
    @Mock lateinit var serviceBundleResolver: ServiceBundleResolver
    @Mock lateinit var slotAvailabilityService: SlotAvailabilityService
    @Mock lateinit var registrationService: RegistrationService
    @Mock lateinit var userRepository: com.qleex.users.repository.UserRepository
    @Mock lateinit var auditService: AuditService

    // Real enrichment with mocked sub-deps (assembleDto has default params) — same as BookingMoveServiceTest.
    @Mock lateinit var reviewRepository: com.qleex.reviews.repository.ReviewRepository
    @Mock lateinit var clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository
    @Mock lateinit var clientTagAssignmentRepository: com.qleex.clientnotes.ClientTagAssignmentRepository
    @Mock lateinit var clientCrmAssembler: com.qleex.clientnotes.ClientCrmAssembler
    @Mock lateinit var chatService: com.qleex.chat.ChatService
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    private val chatPolicy = com.qleex.chat.BookingChatPolicy()

    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    // now = 2026-06-01T12:00:00Z; a walk-in "now".
    private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)
    private val walkInStart = Instant.parse("2026-06-01T12:00:00Z")

    private lateinit var svc: MasterService
    private lateinit var master: MasterProfile
    private lateinit var enrichment: BookingReadEnrichmentService
    private lateinit var service: WalkInBookingService

    /** Build the service with given stub-contact + stub-claim config; default = both flags OFF (current behaviour). */
    private fun buildService(
        stubProps: StubContactProperties = StubContactProperties(),
        claimProps: StubClaimProperties = StubClaimProperties(),
    ) =
        WalkInBookingService(
            bookingRepository, masterProfileRepository, salonMasterRepository, salonResourceRepository, serviceBundleResolver, slotAvailabilityService,
            enrichment, registrationService, userRepository, userAuthIdentityRepository, stubProps, claimProps,
            // Real factory from the same mocks → behavior-preserving: the name-only-stub path still
            // goes through userRepository.countBy/save + meterRegistry exactly as before the extraction.
            com.qleex.clientnotes.StubClientFactory(
                userRepository, stubProps,
                com.qleex.clientnotes.StubCreationRateLimiter(stubProps, clock), meterRegistry,
            ),
            auditService, meterRegistry, objectMapper, clock,
        )

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = BigDecimal.ZERO
        }
        svc = MasterTestFixtures.masterService(master = master, id = serviceId)

        enrichment = BookingReadEnrichmentService(
            reviewRepository, clientNoteRepository, clientTagAssignmentRepository, clientCrmAssembler,
            chatService, chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository,
            bookingRepository, clock,
        )
        service = buildService()

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull()))
            .thenReturn(
                ServiceBundleResolver.ServiceBundle(
                    services = listOf(svc),
                    totalDurationSeconds = svc.durationMinutes * 60L,
                    totalPriceKopecks = svc.priceKopecks,
                    resolvedItems = listOf(
                        ServiceBundleResolver.ResolvedItem(svc, svc.priceKopecks, svc.durationMinutes, null),
                    ),
                ),
            )
        whenever(bookingRepository.nextBookingNumber()).thenReturn(1L)
        whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            TestIdHelper.setId(b, bookingId)
            b
        }
    }

    private fun dto(
        clientId: UUID? = null, clientPhone: String? = null, clientName: String? = null,
        startsAt: Instant = walkInStart,
    ) = WalkInBookingDto(serviceId = serviceId, startsAt = startsAt, clientId = clientId, clientPhone = clientPhone, clientName = clientName)

    @Test
    fun `walk-in for an existing client creates a CONFIRMED WALK_IN booking, audits, counts`() {
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)

        service.createWalkIn(masterUser, dto(clientId = clientId))

        verify(bookingRepository).saveAndFlush(argThat<Booking> {
            status == BookingStatus.CONFIRMED && source == BookingSource.WALK_IN && client.id == clientId
        })
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
        verify(auditService).log(eq("BOOKING_WALK_IN_CREATED"), eq(masterUserId), eq("BOOKING"), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("bookings.walkin_created", "stub", "false").count())
    }

    @Test
    fun `walk-in by phone find-or-creates a stub and names a brand-new one`() {
        val stub = testUser(id = clientId, role = Role.CLIENT)
        whenever(registrationService.findOrCreateUser(eq(AuthProvider.PHONE), eq("+79991234567"), any()))
            .thenReturn(stub to true)

        service.createWalkIn(masterUser, dto(clientPhone = "89991234567", clientName = "Аня"))

        assertEquals("Аня", stub.name)
        verify(userRepository).save(stub)
        assertEquals(1.0, meterRegistry.counter("bookings.walkin_created", "stub", "true").count())
    }

    @Test
    fun `walk-in by phone reuses an existing user and never overwrites their name`() {
        val existing = testUser(id = clientId, role = Role.CLIENT).apply { name = "Настоящее Имя" }
        whenever(registrationService.findOrCreateUser(eq(AuthProvider.PHONE), eq("+79991234567"), any()))
            .thenReturn(existing to false)

        service.createWalkIn(masterUser, dto(clientPhone = "+79991234567", clientName = "Опечатка"))

        assertEquals("Настоящее Имя", existing.name)
        verify(userRepository, never()).save(any<User>())
        assertEquals(1.0, meterRegistry.counter("bookings.walkin_created", "stub", "false").count())
    }

    // ── T2.4 stub-claim flag ON: walk-in by phone for an UNREGISTERED number creates a phone-STUB ──

    @Test
    fun `walk-in by phone with stub-claim ON creates a phone STUB (no auth identity) and records the E164`() {
        service = buildService(claimProps = StubClaimProperties(enabled = true))
        // number is not a registered user, and this master has no prior stub for it
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()))
            .thenReturn(null)
        whenever(userRepository.findFirstByCreatedByMasterIdAndStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(masterId, "+79991234567", ContactKind.STUB))
            .thenReturn(null)
        whenever(userRepository.countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB))
            .thenReturn(0L)
        whenever(userRepository.save(any<User>())).thenAnswer {
            val u = it.arguments[0] as User
            TestIdHelper.setId(u, clientId)
            u
        }

        service.createWalkIn(masterUser, dto(clientPhone = "89991234567", clientName = "Аня"))

        verify(userRepository).save(
            argThat<User> {
                contactKind == ContactKind.STUB && createdByMasterId == masterId &&
                    stubPhoneE164 == "+79991234567" && name == "Аня"
            },
        )
        // legacy auto-promote path must NOT run when the claim flag is on
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
        verify(bookingRepository).saveAndFlush(argThat<Booking> { source == BookingSource.WALK_IN && client.id == clientId })
        assertEquals(1.0, meterRegistry.counter("clients.stub_created", "kind", "phone").count())
    }

    @Test
    fun `walk-in by phone with stub-claim ON surfaces a retryable 409 (not 500) when a concurrent stub create wins the race`() {
        service = buildService(claimProps = StubClaimProperties(enabled = true))
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()))
            .thenReturn(null)
        whenever(userRepository.findFirstByCreatedByMasterIdAndStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(masterId, "+79991234567", ContactKind.STUB))
            .thenReturn(null)
        whenever(userRepository.countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB))
            .thenReturn(0L)
        whenever(userRepository.save(any<User>())).thenAnswer {
            val u = it.arguments[0] as User
            TestIdHelper.setId(u, clientId)
            u
        }
        // The deferred stub INSERT flushes during the booking saveAndFlush; the V66 partial unique index
        // rejects the loser of a concurrent same-(master, phone) stub create.
        whenever(bookingRepository.saveAndFlush(any<Booking>())).thenThrow(
            DataIntegrityViolationException(
                "could not execute statement",
                RuntimeException("ERROR: duplicate key value violates unique constraint \"uq_users_stub_phone_per_master\""),
            ),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto(clientPhone = "89991234567", clientName = "Аня"))
        }
        assertTrue(ex.message!!.contains("повторите"), "must surface a retryable conflict, not an opaque 500")
    }

    @Test
    fun `walk-in by phone with stub-claim ON attaches to an already-registered user (no stub created)`() {
        service = buildService(claimProps = StubClaimProperties(enabled = true))
        val registered = testUser(id = clientId, role = Role.CLIENT).apply { name = "Настоящее Имя" }
        val identity = com.qleex.users.entity.UserAuthIdentity(
            user = registered, provider = AuthProvider.PHONE, providerUserId = "+79991234567",
            verified = true, accountContext = com.qleex.auth.AccountContext.CLIENT,
        )
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()))
            .thenReturn(identity)

        service.createWalkIn(masterUser, dto(clientPhone = "+79991234567", clientName = "Опечатка"))

        // attach to the real user; never create a stub, never overwrite their name
        verify(userRepository, never()).save(any<User>())
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
        assertEquals("Настоящее Имя", registered.name)
        verify(bookingRepository).saveAndFlush(argThat<Booking> { client.id == clientId && source == BookingSource.WALK_IN })
    }

    @Test
    fun `walk-in by phone with stub-claim ON reuses this master's existing phone-stub (no duplicate)`() {
        service = buildService(claimProps = StubClaimProperties(enabled = true))
        val existingStub = testUser(id = clientId, role = Role.CLIENT).apply {
            contactKind = ContactKind.STUB; createdByMasterId = masterId; stubPhoneE164 = "+79991234567"; name = "Аня"
        }
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()))
            .thenReturn(null)
        whenever(userRepository.findFirstByCreatedByMasterIdAndStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(masterId, "+79991234567", ContactKind.STUB))
            .thenReturn(existingStub)

        service.createWalkIn(masterUser, dto(clientPhone = "+79991234567", clientName = "Аня"))

        verify(userRepository, never()).save(any<User>())
        verify(bookingRepository).saveAndFlush(argThat<Booking> { client.id == clientId && source == BookingSource.WALK_IN })
    }

    @Test
    fun `walk-in back-dated beyond the past window is rejected`() {
        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto(clientId = clientId, startsAt = walkInStart.minusSeconds(13 * 3600)))
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `walk-in with neither clientId nor phone is rejected`() {
        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto())
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `walk-in for a clientId that is NOT this master's client is rejected (no foreign linking)`() {
        val foreign = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(foreign))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertThrows(com.qleex.common.exception.NotFoundException::class.java) {
            service.createWalkIn(masterUser, dto(clientId = clientId))
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `walk-in with both clientId and phone is rejected`() {
        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto(clientId = clientId, clientPhone = "+79991234567"))
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `salon-owner walk-in sets salonMaster on the booking (ownership validated)`() {
        master.profileType = MasterProfileType.SALON_OWNER
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        val salonMasterId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        val salonMock = mock<Salon> { on { owner } doReturn masterUser }
        val sm = mock<SalonMaster> {
            on { isActive } doReturn true
            on { salon } doReturn salonMock
        }
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(sm))

        service.createWalkIn(
            masterUser,
            WalkInBookingDto(serviceId = serviceId, startsAt = walkInStart, clientId = clientId, salonMasterId = salonMasterId),
        )

        verify(bookingRepository).saveAndFlush(argThat<Booking> { salonMaster === sm && source == BookingSource.WALK_IN })
    }

    @Test
    fun `salon walk-in for a salonMaster of another owner is rejected`() {
        master.profileType = MasterProfileType.SALON_OWNER
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        val salonMasterId = UUID.fromString("00000000-0000-0000-0000-000000000098")
        val otherOwner = testUser(id = UUID.fromString("000000ff-0000-0000-0000-000000000000"), role = Role.MASTER)
        val salonMock = mock<Salon> { on { owner } doReturn otherOwner }
        val sm = mock<SalonMaster> {
            on { isActive } doReturn true
            on { salon } doReturn salonMock
        }
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(sm))

        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(
                masterUser,
                WalkInBookingDto(serviceId = serviceId, startsAt = walkInStart, clientId = clientId, salonMasterId = salonMasterId),
            )
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `salon-owner walk-in sets salonResource on the booking (ownership validated)`() {
        master.profileType = MasterProfileType.SALON_OWNER
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        val resourceId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
        val salonMock = mock<Salon> { on { owner } doReturn masterUser }
        val resource = mock<com.qleex.salons.entity.SalonResource> {
            on { isActive } doReturn true
            on { salon } doReturn salonMock
        }
        whenever(salonResourceRepository.findById(resourceId)).thenReturn(Optional.of(resource))

        service.createWalkIn(
            masterUser,
            WalkInBookingDto(serviceId = serviceId, startsAt = walkInStart, clientId = clientId, salonResourceId = resourceId),
        )

        verify(bookingRepository).saveAndFlush(argThat<Booking> { salonResource === resource && source == BookingSource.WALK_IN })
    }

    @Test
    fun `salon walk-in for a salonResource of another salon is rejected`() {
        master.profileType = MasterProfileType.SALON_OWNER
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        val resourceId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
        val otherOwner = testUser(id = UUID.fromString("000000fe-0000-0000-0000-000000000000"), role = Role.MASTER)
        val salonMock = mock<Salon> { on { owner } doReturn otherOwner }
        val resource = mock<com.qleex.salons.entity.SalonResource> {
            on { isActive } doReturn true
            on { salon } doReturn salonMock
        }
        whenever(salonResourceRepository.findById(resourceId)).thenReturn(Optional.of(resource))

        assertThrows(NotFoundException::class.java) {
            service.createWalkIn(
                masterUser,
                WalkInBookingDto(serviceId = serviceId, startsAt = walkInStart, clientId = clientId, salonResourceId = resourceId),
            )
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `name-only walk-in with the flag ON creates a STUB client (no identity)`() {
        service = buildService(StubContactProperties(enabled = true, maxActiveStubsPerMaster = 1000))
        whenever(userRepository.countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB))
            .thenReturn(0L)
        whenever(userRepository.save(any<User>())).thenAnswer {
            val u = it.arguments[0] as User
            TestIdHelper.setId(u, clientId)
            u
        }

        service.createWalkIn(masterUser, dto(clientName = "Гость Иван"))

        verify(userRepository).save(
            argThat<User> {
                contactKind == ContactKind.STUB && createdByMasterId == masterId && name == "Гость Иван" && role == Role.CLIENT
            },
        )
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
        verify(bookingRepository).saveAndFlush(argThat<Booking> { source == BookingSource.WALK_IN && client.id == clientId })
        assertEquals(1.0, meterRegistry.counter("clients.stub_created", "kind", "name_only").count())
    }

    @Test
    fun `name-only walk-in with the flag OFF is rejected (phone still required)`() {
        // default service from setUp = flag OFF
        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto(clientName = "Гость"))
        }
        verify(userRepository, never()).save(any<User>())
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `name-only walk-in beyond the per-master stub cap is rejected`() {
        service = buildService(StubContactProperties(enabled = true, maxActiveStubsPerMaster = 2))
        whenever(userRepository.countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB))
            .thenReturn(2L)

        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto(clientName = "Третий"))
        }
        verify(userRepository, never()).save(any<User>())
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `BLOCKED master can still create a walk-in (offline access is never moderation-gated)`() {
        master.moderationStatus = com.qleex.masters.enums.MasterModerationStatus.BLOCKED
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)

        service.createWalkIn(masterUser, dto(clientId = clientId))

        verify(bookingRepository).saveAndFlush(argThat<Booking> {
            status == BookingStatus.CONFIRMED && source == BookingSource.WALK_IN && client.id == clientId
        })
    }

    @Test
    fun `slot overlap surfaces as a 409 business rule`() {
        val existing = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(existing))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(bookingRepository.saveAndFlush(any<Booking>()))
            .thenThrow(DataIntegrityViolationException("no_master_double_booking"))

        assertThrows(BusinessRuleException::class.java) {
            service.createWalkIn(masterUser, dto(clientId = clientId))
        }
    }
}
