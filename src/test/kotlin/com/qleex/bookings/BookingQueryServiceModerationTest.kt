package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.repository.BookingRepository
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.payments.PaymentQueryService
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Moderation read gate: a BLOCKED master's booking list/page shows ONLY OFFLINE walk-ins
 * — every online booking is hidden. A non-blocked master (and any client) sees everything.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BookingQueryServiceModerationTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var paymentQueryService: PaymentQueryService
    @Mock lateinit var bookingServiceItemRepository: com.qleex.bookings.repository.BookingServiceItemRepository
    @Mock lateinit var reviewRepository: com.qleex.reviews.repository.ReviewRepository
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository

    // enrichment sub-deps (real enrichment, mocked deps)
    @Mock lateinit var clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository
    @Mock lateinit var clientTagAssignmentRepository: com.qleex.clientnotes.ClientTagAssignmentRepository
    @Mock lateinit var clientCrmAssembler: com.qleex.clientnotes.ClientCrmAssembler
    @Mock lateinit var chatService: com.qleex.chat.ChatService
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    private val chatPolicy = com.qleex.chat.BookingChatPolicy()

    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val client = testUser(id = clientId, role = Role.CLIENT)

    private lateinit var master: MasterProfile
    private lateinit var svc: MasterService
    private lateinit var service: BookingQueryService

    private var seq = 0
    private fun booking(source: BookingSource): Booking {
        val b = Booking(
            client = client, master = master, service = svc,
            startsAt = Instant.parse("2026-06-01T14:00:00Z"),
            endsAt = Instant.parse("2026-06-01T15:00:00Z"),
            status = com.qleex.bookings.enums.BookingStatus.CONFIRMED, source = source,
        )
        TestIdHelper.setId(b, UUID.fromString("00000000-0000-0000-0000-0000000000${(90 + seq++).toString().padStart(2, '0')}"))
        return b
    }

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, id = masterId)
        svc = MasterTestFixtures.masterService(master = master, id = serviceId)

        val enrichment = BookingReadEnrichmentService(
            reviewRepository, clientNoteRepository, clientTagAssignmentRepository, clientCrmAssembler,
            chatService, chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository,
            bookingRepository, clock,
        )
        service = BookingQueryService(
            bookingRepository, masterProfileRepository, paymentQueryService, bookingServiceItemRepository,
            enrichment, reviewRepository, userAuthIdentityRepository, clock,
        )
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        // Master read path runs batchEnrichClientDtos → computeSegment returns a non-null
        // ClientSegment, so it must be stubbed. All other enrichment repos return empty
        // collections via Mockito defaults, which the real enrichment tolerates.
        whenever(clientCrmAssembler.computeSegment(any(), anyOrNull(), any()))
            .thenReturn(com.qleex.clientnotes.enums.ClientSegment.NEW)
    }

    // ── getMyBookings (legacy list) ──

    @Test
    fun `BLOCKED master getMyBookings returns only WALK_IN bookings`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        val online = booking(BookingSource.DIRECT)
        val walkIn = booking(BookingSource.WALK_IN)
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(eq(masterId), any()))
            .thenReturn(PageImpl(listOf(online, walkIn)))

        val result = service.getMyBookings(masterUser)

        assertEquals(1, result.size)
        assertTrue(result.all { it.source == BookingSource.WALK_IN })
    }

    @Test
    fun `APPROVED master getMyBookings returns all bookings`() {
        master.moderationStatus = MasterModerationStatus.APPROVED
        val online = booking(BookingSource.DIRECT)
        val walkIn = booking(BookingSource.WALK_IN)
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(eq(masterId), any()))
            .thenReturn(PageImpl(listOf(online, walkIn)))

        val result = service.getMyBookings(masterUser)

        assertEquals(2, result.size)
    }

    @Test
    fun `PAUSED master getMyBookings returns all bookings`() {
        master.moderationStatus = MasterModerationStatus.PAUSED
        val online = booking(BookingSource.SEARCH)
        val walkIn = booking(BookingSource.WALK_IN)
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(eq(masterId), any()))
            .thenReturn(PageImpl(listOf(online, walkIn)))

        val result = service.getMyBookings(masterUser)

        assertEquals(2, result.size)
    }

    // ── getMyBookingsPaged (pushes source predicate into the repo query) ──

    @Test
    fun `BLOCKED master getMyBookingsPaged queries WALK_IN-only source`() {
        master.moderationStatus = MasterModerationStatus.BLOCKED
        val walkIn = booking(BookingSource.WALK_IN)
        whenever(
            bookingRepository.findAllFilteredBySource(anyOrNull(), anyOrNull(), eq(masterId), eq(BookingSource.WALK_IN), any()),
        ).thenReturn(PageImpl(listOf(walkIn), PageRequest.of(0, 20), 1))

        val result = service.getMyBookingsPaged(masterUser, 0, 20)

        assertEquals(1, result.items.size)
        assertTrue(result.items.all { it.source == BookingSource.WALK_IN })
        verify(bookingRepository).findAllFilteredBySource(anyOrNull(), anyOrNull(), eq(masterId), eq(BookingSource.WALK_IN), any())
        verify(bookingRepository, never()).findAllFiltered(anyOrNull(), anyOrNull(), any(), anyOrNull(), anyOrNull(), any<Pageable>())
    }

    @Test
    fun `APPROVED master getMyBookingsPaged uses the unrestricted query`() {
        master.moderationStatus = MasterModerationStatus.APPROVED
        val online = booking(BookingSource.DIRECT)
        val walkIn = booking(BookingSource.WALK_IN)
        whenever(
            bookingRepository.findAllFiltered(anyOrNull(), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull(), any()),
        ).thenReturn(PageImpl(listOf(online, walkIn), PageRequest.of(0, 20), 2))

        val result = service.getMyBookingsPaged(masterUser, 0, 20)

        assertEquals(2, result.items.size)
        verify(bookingRepository, never()).findAllFilteredBySource(anyOrNull(), anyOrNull(), any(), any(), any())
    }

    // ── clients are never gated by master moderation ──

    @Test
    fun `client getMyBookings is unaffected`() {
        val online = booking(BookingSource.DIRECT)
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(eq(clientId), any()))
            .thenReturn(PageImpl(listOf(online)))

        val result = service.getMyBookings(client)

        assertEquals(1, result.size)
    }
}
