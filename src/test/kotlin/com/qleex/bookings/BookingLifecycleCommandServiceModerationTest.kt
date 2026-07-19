package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.policy.BookingLifecyclePolicy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.PaymentService
import com.qleex.promo.PromoCodeService
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * Moderation access gate on master lifecycle actions: a BLOCKED individual master loses
 * access to their ONLINE bookings (every [BookingSource] except [BookingSource.WALK_IN])
 * but keeps full control over OFFLINE walk-ins. Only BLOCKED triggers the gate — an
 * APPROVED (or PAUSED) master is unaffected.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BookingLifecycleCommandServiceModerationTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var paymentQueryService: PaymentQueryService
    @Mock lateinit var outboxService: com.qleex.common.outbox.OutboxService
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var promoCodeService: PromoCodeService
    @Mock lateinit var fundingReversalService: BookingFundingReversalService

    // Real enrichment with mocked sub-deps (same pattern as WalkInBookingServiceTest).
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
    private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val client = testUser(id = clientId, role = Role.CLIENT)

    private lateinit var master: MasterProfile
    private lateinit var svc: MasterService
    private lateinit var service: BookingLifecycleCommandService

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, id = masterId)
        svc = MasterTestFixtures.masterService(master = master, id = serviceId)

        val enrichment = BookingReadEnrichmentService(
            reviewRepository, clientNoteRepository, clientTagAssignmentRepository, clientCrmAssembler,
            chatService, chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository,
            bookingRepository, clock,
        )

        service = BookingLifecycleCommandService(
            bookingRepository, paymentService, paymentQueryService, outboxService, auditService,
            promoCodeService, fundingReversalService, enrichment, BookingLifecyclePolicy(),
            meterRegistry, clock, objectMapper,
        )

        whenever(paymentService.resolveNoShowAction(any())).thenReturn(PaymentAction.VoidAuth)
        whenever(fundingReversalService.reverseAll(any(), any(), any())).thenReturn(
            CancellationFinancialResult(PaymentAction.VoidAuth, null),
        )
    }

    private fun booking(source: BookingSource, status: BookingStatus): Booking {
        val b = Booking(
            client = client, master = master, service = svc,
            startsAt = Instant.parse("2026-06-01T14:00:00Z"),
            endsAt = Instant.parse("2026-06-01T15:00:00Z"),
            status = status, source = source,
        )
        TestIdHelper.setId(b, bookingId)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(b))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        return b
    }

    // ── BLOCKED master: ONLINE booking → denied (throws NotFound, no state change) ──

    @Test
    fun `BLOCKED master confirm on an ONLINE booking is denied`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.DIRECT, BookingStatus.PENDING)
        assertThrows(NotFoundException::class.java) { service.confirmBooking(masterUser, bookingId) }
        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `BLOCKED master complete on an ONLINE booking is denied`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.SEARCH, BookingStatus.CONFIRMED)
        assertThrows(NotFoundException::class.java) { service.completeBooking(masterUser, bookingId) }
        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `BLOCKED master no-show on an ONLINE booking is denied`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.FAVORITE, BookingStatus.CONFIRMED)
        assertThrows(NotFoundException::class.java) { service.markNoShow(masterUser, bookingId) }
        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `BLOCKED master cancel on an ONLINE booking is denied`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.DIRECT, BookingStatus.CONFIRMED)
        assertThrows(NotFoundException::class.java) {
            service.cancelBooking(masterUser, bookingId, CancelBookingDto("no"))
        }
        verify(bookingRepository, never()).save(any<Booking>())
    }

    // ── BLOCKED master: OFFLINE walk-in → still fully actionable ──

    @Test
    fun `BLOCKED master confirm on a WALK_IN booking succeeds`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.WALK_IN, BookingStatus.PENDING)
        service.confirmBooking(masterUser, bookingId)
        verify(bookingRepository).save(any<Booking>())
    }

    @Test
    fun `BLOCKED master complete on a WALK_IN booking succeeds`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.WALK_IN, BookingStatus.CONFIRMED)
        service.completeBooking(masterUser, bookingId)
        verify(bookingRepository).save(any<Booking>())
    }

    @Test
    fun `BLOCKED master no-show on a WALK_IN booking succeeds`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.WALK_IN, BookingStatus.CONFIRMED)
        service.markNoShow(masterUser, bookingId)
        verify(bookingRepository).save(any<Booking>())
    }

    @Test
    fun `BLOCKED master cancel on a WALK_IN booking succeeds`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.WALK_IN, BookingStatus.CONFIRMED)
        service.cancelBooking(masterUser, bookingId, CancelBookingDto("done"))
        verify(bookingRepository).save(any<Booking>())
    }

    // ── APPROVED / PAUSED master: unaffected on ONLINE bookings ──

    @Test
    fun `APPROVED master confirm on an ONLINE booking succeeds`() {
        master.moderationStatus = MasterModerationStatus.APPROVED
        booking(BookingSource.DIRECT, BookingStatus.PENDING)
        service.confirmBooking(masterUser, bookingId)
        verify(bookingRepository).save(any<Booking>())
    }

    @Test
    fun `PAUSED master complete on an ONLINE booking succeeds`() {
        master.moderationStatus = MasterModerationStatus.PAUSED
        booking(BookingSource.DIRECT, BookingStatus.CONFIRMED)
        service.completeBooking(masterUser, bookingId)
        verify(bookingRepository).save(any<Booking>())
    }

    // ── Client cancel path is never gated by master moderation ──

    @Test
    fun `client cancel on an ONLINE booking of a BLOCKED master still works`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        booking(BookingSource.DIRECT, BookingStatus.PENDING)
        service.cancelBooking(client, bookingId, CancelBookingDto("changed my mind"))
        verify(bookingRepository).save(any<Booking>())
    }
}
