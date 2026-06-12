package com.qleex.support

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.support.dto.CreateReplyDto
import com.qleex.support.dto.CreateTicketDto
import com.qleex.support.entity.SupportTicket
import com.qleex.support.entity.TicketReply
import com.qleex.support.enums.*
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.support.repository.TicketReplyRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import java.time.Instant
import java.util.*

@ExtendWith(MockitoExtension::class)
class SupportTicketServiceTest {

    @Mock lateinit var ticketRepository: SupportTicketRepository

    @Mock lateinit var replyRepository: TicketReplyRepository

    @Mock lateinit var ticketRatingRepository: com.qleex.support.repository.TicketRatingRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var auditService: AuditService

    private lateinit var service: SupportTicketService
    private val fixedClock = java.time.Clock.fixed(java.time.Instant.parse("2026-01-15T10:00:00Z"), java.time.ZoneId.of("UTC"))

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val supportUserId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val ticketId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val replyId = UUID.fromString("00000000-0000-0000-0000-000000000200")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Test Client")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, name = "Test Master")
    private val supportUser = testUser(id = supportUserId, role = Role.SUPPORT, name = "Support Agent")
    private val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun sampleMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Test Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun sampleService(): MasterService {
        val svc = MasterService(master = sampleMasterProfile(), name = "Haircut", priceKopecks = 150000, durationMinutes = 60)
        setId(svc, serviceId)
        return svc
    }

    private fun sampleBooking(): Booking {
        val master = sampleMasterProfile()
        val svc = MasterService(master = master, name = "Haircut", priceKopecks = 150000, durationMinutes = 60)
        setId(svc, serviceId)
        val booking = Booking(
            client = clientUser, master = master, service = svc,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        )
        setId(booking, bookingId)
        return booking
    }

    private fun sampleTicket(
        author: com.qleex.users.entity.User = clientUser,
        status: TicketStatus = TicketStatus.OPEN,
        type: TicketType = TicketType.GENERAL,
        booking: Booking? = null,
    ): SupportTicket {
        // updatedAt pinned before fixedClock (2026-01-15) so assertions like
        // `ticket.updatedAt >= oldUpdatedAt` hold after the service sets it to fixedClock.
        val before = fixedClock.instant().minusSeconds(3600)
        val ticket = SupportTicket(
            author = author, booking = booking, type = type,
            status = status, category = TicketCategory.OTHER,
            replyCount = 1, lastReplyAt = before,
            lastReplyPreview = "Hello", lastReplyByRole = author.role,
            updatedAt = before,
        )
        setId(ticket, ticketId)
        return ticket
    }

    @BeforeEach
    fun setUp() {
        service = SupportTicketService(
            ticketRepository = ticketRepository,
            replyRepository = replyRepository,
            ticketRatingRepository = ticketRatingRepository,
            bookingRepository = bookingRepository,
            userRepository = userRepository,
            outboxService = outboxService,
            auditService = auditService,
            objectMapper = tools.jackson.databind.json.JsonMapper.builder().build(),
            clock = fixedClock,
            identityRepository = org.mockito.kotlin.mock(),
            lifecycleEmailService = org.mockito.kotlin.mock(),
            ticketCtaBase = "https://support.qleex.com/tickets",
        )
    }

    // --- createTicket ---

    // --- rateTicket (CSAT) ---

    @Test
    fun `rateTicket saves rating for author on resolved ticket`() {
        val ticket = sampleTicket(author = clientUser, status = TicketStatus.RESOLVED)
        whenever(ticketRepository.findById(ticketId)).thenReturn(java.util.Optional.of(ticket))
        whenever(ticketRatingRepository.existsByTicketId(ticketId)).thenReturn(false)

        service.rateTicket(clientUser, ticketId, com.qleex.support.dto.RateTicketDto(score = 5, comment = "Спасибо"))

        verify(ticketRatingRepository).saveAndFlush(org.mockito.kotlin.any())
    }

    @Test
    fun `rateTicket rejects non-author`() {
        val ticket = sampleTicket(author = clientUser, status = TicketStatus.RESOLVED)
        whenever(ticketRepository.findById(ticketId)).thenReturn(java.util.Optional.of(ticket))
        org.junit.jupiter.api.assertThrows<org.springframework.security.access.AccessDeniedException> {
            service.rateTicket(otherUser, ticketId, com.qleex.support.dto.RateTicketDto(score = 5))
        }
        verify(ticketRatingRepository, org.mockito.kotlin.never()).save(org.mockito.kotlin.any())
    }

    @Test
    fun `rateTicket rejects unresolved ticket`() {
        val ticket = sampleTicket(author = clientUser, status = TicketStatus.OPEN)
        whenever(ticketRepository.findById(ticketId)).thenReturn(java.util.Optional.of(ticket))
        org.junit.jupiter.api.assertThrows<com.qleex.common.exception.BusinessRuleException> {
            service.rateTicket(clientUser, ticketId, com.qleex.support.dto.RateTicketDto(score = 4))
        }
    }

    @Test
    fun `rateTicket rejects duplicate rating`() {
        val ticket = sampleTicket(author = clientUser, status = TicketStatus.CLOSED)
        whenever(ticketRepository.findById(ticketId)).thenReturn(java.util.Optional.of(ticket))
        whenever(ticketRatingRepository.existsByTicketId(ticketId)).thenReturn(true)
        org.junit.jupiter.api.assertThrows<com.qleex.common.exception.BusinessRuleException> {
            service.rateTicket(clientUser, ticketId, com.qleex.support.dto.RateTicketDto(score = 4))
        }
    }

    @Test
    fun `createTicket succeeds with GENERAL type`() {
        val dto = CreateTicketDto(type = TicketType.GENERAL, message = "Need help")
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            (inv.arguments[0] as SupportTicket).also { setId(it, ticketId) }
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }

        val result = service.createTicket(clientUser, dto)

        assertEquals(TicketType.GENERAL, result.ticket.type)
        assertEquals(1, result.replies.size)
        assertEquals("Need help", result.replies[0].message)
        assertNull(result.booking)
    }

    @Test
    fun `createTicket succeeds with COMPLAINT type and valid booking`() {
        val booking = sampleBooking()
        val dto = CreateTicketDto(type = TicketType.COMPLAINT, bookingId = bookingId, message = "Bad service")
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            (inv.arguments[0] as SupportTicket).also { setId(it, ticketId) }
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }

        val result = service.createTicket(clientUser, dto)

        assertEquals(TicketType.COMPLAINT, result.ticket.type)
        assertNotNull(result.booking)
        assertEquals(bookingId, result.booking!!.id)
    }

    @Test
    fun `createTicket throws when COMPLAINT without bookingId`() {
        val dto = CreateTicketDto(type = TicketType.COMPLAINT, message = "Bad service")

        assertThrows(IllegalArgumentException::class.java) {
            service.createTicket(clientUser, dto)
        }
    }

    @Test
    fun `createTicket throws when COMPLAINT with non-existent booking`() {
        val dto = CreateTicketDto(type = TicketType.COMPLAINT, bookingId = bookingId, message = "Bad service")
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            service.createTicket(clientUser, dto)
        }
    }

    @Test
    fun `createTicket throws when user is not party to booking`() {
        val booking = sampleBooking()
        val dto = CreateTicketDto(type = TicketType.COMPLAINT, bookingId = bookingId, message = "Bad service")
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) {
            service.createTicket(otherUser, dto)
        }
    }

    @Test
    fun `createTicket stores first reply and denormalized summary`() {
        val dto = CreateTicketDto(type = TicketType.GENERAL, message = "Help me please")
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            val t = inv.arguments[0] as SupportTicket
            setId(t, ticketId)
            assertEquals(1, t.replyCount)
            assertEquals("Help me please", t.lastReplyPreview)
            assertEquals(Role.CLIENT, t.lastReplyByRole)
            t
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }

        service.createTicket(clientUser, dto)

        verify(ticketRepository).save(any<SupportTicket>())
        verify(replyRepository).save(any<TicketReply>())
    }

    @Test
    fun `createTicket publishes TICKET_CREATED event`() {
        val dto = CreateTicketDto(type = TicketType.GENERAL, message = "Hello")
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            (inv.arguments[0] as SupportTicket).also { setId(it, ticketId) }
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }

        service.createTicket(clientUser, dto)

        verify(outboxService).publish(argThat { this is DomainEvent.TicketCreated })
    }

    @Test
    fun `createTicket logs audit with category and severity`() {
        val dto = CreateTicketDto(
            type = TicketType.GENERAL, message = "Help",
            category = TicketCategory.PAYMENT, severity = TicketSeverity.URGENT,
        )
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            (inv.arguments[0] as SupportTicket).also { setId(it, ticketId) }
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }

        service.createTicket(clientUser, dto)

        verify(auditService).log(
            eq("TICKET_CREATED"), eq(clientId), eq("TICKET"), eq(ticketId.toString()),
            argThat { contains("PAYMENT") && contains("URGENT") },
            isNull(), isNull(), isNull(), isNull(),
        )
    }

    @Test
    fun `createTicket trims message whitespace`() {
        val dto = CreateTicketDto(type = TicketType.GENERAL, message = "  Hello  ")
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            (inv.arguments[0] as SupportTicket).also { setId(it, ticketId) }
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            val reply = inv.arguments[0] as TicketReply
            assertEquals("Hello", reply.message)
            setId(reply, replyId)
            reply
        }

        service.createTicket(clientUser, dto)
    }

    @Test
    fun `createTicket rejects blank-after-trim message`() {
        val dto = CreateTicketDto(type = TicketType.GENERAL, message = "   ")

        assertThrows(IllegalArgumentException::class.java) {
            service.createTicket(clientUser, dto)
        }
    }

    @Test
    fun `createTicket rate limit blocks after 5 tickets`() {
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { inv ->
            (inv.arguments[0] as SupportTicket).also { setId(it, UUID.randomUUID()) }
        }
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, UUID.randomUUID()) }
        }

        val dto = CreateTicketDto(type = TicketType.GENERAL, message = "Hello")
        repeat(5) { service.createTicket(clientUser, dto) }

        assertThrows(BusinessRuleException::class.java) {
            service.createTicket(clientUser, dto)
        }
    }

    // --- listMyTickets ---

    @Test
    fun `listMyTickets returns only user tickets sorted by updatedAt`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findAllByAuthorIdOrderByUpdatedAtDesc(eq(clientId), any()))
            .thenReturn(PageImpl(listOf(ticket)))

        val result = service.listMyTickets(clientUser, null, 0, 20)

        assertEquals(1, result.size)
        assertEquals(ticketId, result[0].id)
    }

    @Test
    fun `listMyTickets supports status filter`() {
        val ticket = sampleTicket(status = TicketStatus.OPEN)
        whenever(ticketRepository.findAllByAuthorIdAndStatusInOrderByUpdatedAtDesc(eq(clientId), eq(listOf(TicketStatus.OPEN)), any()))
            .thenReturn(PageImpl(listOf(ticket)))

        val result = service.listMyTickets(clientUser, TicketStatus.OPEN, 0, 20)

        assertEquals(1, result.size)
        assertEquals(TicketStatus.OPEN, result[0].status)
    }

    @Test
    fun `listMyTickets does not return other users tickets`() {
        whenever(ticketRepository.findAllByAuthorIdOrderByUpdatedAtDesc(eq(otherUser.id!!), any()))
            .thenReturn(PageImpl(emptyList()))

        val result = service.listMyTickets(otherUser, null, 0, 20)

        assertTrue(result.isEmpty())
    }

    // --- getTicketDetail ---

    @Test
    fun `getTicketDetail returns ticket for owner`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(ticketId))
            .thenReturn(emptyList())

        val result = service.getTicketDetail(clientUser, ticketId)

        assertEquals(ticketId, result.ticket.id)
    }

    @Test
    fun `getTicketDetail returns ticket for SUPPORT user with internal notes`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.findAllByTicketIdOrderByCreatedAtAsc(ticketId))
            .thenReturn(emptyList())

        val result = service.getTicketDetail(supportUser, ticketId)

        assertEquals(ticketId, result.ticket.id)
        verify(replyRepository).findAllByTicketIdOrderByCreatedAtAsc(ticketId)
        verify(replyRepository, never()).findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(any())
    }

    @Test
    fun `getTicketDetail filters out internal notes for non-staff`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(ticketId))
            .thenReturn(emptyList())

        service.getTicketDetail(clientUser, ticketId)

        verify(replyRepository).findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(ticketId)
        verify(replyRepository, never()).findAllByTicketIdOrderByCreatedAtAsc(any())
    }

    @Test
    fun `getTicketDetail marks unread as read for owner`() {
        val ticket = sampleTicket()
        ticket.hasUnreadStaffReply = true
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(ticketId))
            .thenReturn(emptyList())
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.getTicketDetail(clientUser, ticketId)

        assertFalse(ticket.hasUnreadStaffReply)
        verify(ticketRepository).save(ticket)
    }

    @Test
    fun `getTicketDetail throws for non-owner non-support`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))

        assertThrows(NotFoundException::class.java) {
            service.getTicketDetail(otherUser, ticketId)
        }
    }

    // --- addReply ---

    @Test
    fun `addReply succeeds for ticket owner and bumps updatedAt`() {
        val ticket = sampleTicket()
        val oldUpdatedAt = ticket.updatedAt
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        val result = service.addReply(clientUser, ticketId, CreateReplyDto(message = "Thanks"))

        assertEquals("Thanks", result.message)
        assertEquals(2, ticket.replyCount)
        assertTrue(ticket.updatedAt >= oldUpdatedAt)
    }

    @Test
    fun `addReply succeeds for SUPPORT user with internal note`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            val reply = inv.arguments[0] as TicketReply
            assertTrue(reply.isInternal)
            setId(reply, replyId)
            reply
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        val result = service.addReply(supportUser, ticketId, CreateReplyDto(message = "Internal note", isInternal = true))

        assertTrue(result.isInternal)
        // Internal notes don't update user-visible summary
        assertEquals(Role.CLIENT, ticket.lastReplyByRole)
    }

    @Test
    fun `addReply throws for CLOSED ticket`() {
        val ticket = sampleTicket(status = TicketStatus.CLOSED)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))

        assertThrows(BusinessRuleException::class.java) {
            service.addReply(clientUser, ticketId, CreateReplyDto(message = "Hello"))
        }
    }

    @Test
    fun `addReply auto-transitions OPEN to IN_PROGRESS when support replies`() {
        val ticket = sampleTicket(status = TicketStatus.OPEN)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(supportUser, ticketId, CreateReplyDto(message = "Working on it"))

        assertEquals(TicketStatus.IN_PROGRESS, ticket.status)
    }

    @Test
    fun `addReply auto-transitions RESOLVED to OPEN when user replies and publishes TICKET_REOPENED`() {
        val ticket = sampleTicket(status = TicketStatus.RESOLVED)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(clientUser, ticketId, CreateReplyDto(message = "Still broken"))

        assertEquals(TicketStatus.OPEN, ticket.status)
        verify(outboxService).publish(argThat { this is DomainEvent.TicketReopened })
    }

    @Test
    fun `addReply sets hasUnreadStaffReply when support replies`() {
        val ticket = sampleTicket()
        ticket.hasUnreadStaffReply = false
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(supportUser, ticketId, CreateReplyDto(message = "Reply"))

        assertTrue(ticket.hasUnreadStaffReply)
    }

    @Test
    fun `addReply clears hasUnreadStaffReply when user replies`() {
        val ticket = sampleTicket()
        ticket.hasUnreadStaffReply = true
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(clientUser, ticketId, CreateReplyDto(message = "Reply"))

        assertFalse(ticket.hasUnreadStaffReply)
    }

    @Test
    fun `addReply updates denormalized summary correctly`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(clientUser, ticketId, CreateReplyDto(message = "Updated message"))

        assertEquals(2, ticket.replyCount)
        assertEquals("Updated message", ticket.lastReplyPreview)
        assertEquals(Role.CLIENT, ticket.lastReplyByRole)
        assertNotNull(ticket.lastReplyAt)
    }

    // --- firstReplyAt ---

    @Test
    fun `firstReplyAt set on first staff non-internal reply`() {
        val ticket = sampleTicket(status = TicketStatus.OPEN)
        assertNull(ticket.firstReplyAt)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        val result = service.addReply(supportUser, ticketId, CreateReplyDto(message = "We are looking into it"))

        assertNotNull(ticket.firstReplyAt)
        assertEquals(ticket.firstReplyAt, result.createdAt)
    }

    @Test
    fun `firstReplyAt immutable on second staff reply`() {
        val originalTime = Instant.parse("2025-01-01T00:00:00Z")
        val ticket = sampleTicket(status = TicketStatus.IN_PROGRESS)
        ticket.firstReplyAt = originalTime
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(supportUser, ticketId, CreateReplyDto(message = "Follow-up"))

        assertEquals(originalTime, ticket.firstReplyAt)
    }

    @Test
    fun `firstReplyAt not set on internal reply`() {
        val ticket = sampleTicket(status = TicketStatus.OPEN)
        assertNull(ticket.firstReplyAt)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(supportUser, ticketId, CreateReplyDto(message = "Internal note", isInternal = true))

        assertNull(ticket.firstReplyAt)
    }

    @Test
    fun `firstReplyAt not set when author replies to own ticket`() {
        val supportAuthor = testUser(id = supportUserId, role = Role.SUPPORT, name = "Support Author")
        val ticket = sampleTicket(author = supportAuthor, status = TicketStatus.OPEN)
        assertNull(ticket.firstReplyAt)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(supportAuthor, ticketId, CreateReplyDto(message = "Self-reply"))

        assertNull(ticket.firstReplyAt)
    }

    @Test
    fun `addReply rate limit blocks after 20 replies`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, UUID.randomUUID()) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        val dto = CreateReplyDto(message = "Reply")
        repeat(20) { service.addReply(clientUser, ticketId, dto) }

        assertThrows(BusinessRuleException::class.java) {
            service.addReply(clientUser, ticketId, dto)
        }
    }

    // --- changeStatus ---

    @Test
    fun `changeStatus updates ticket and bumps updatedAt`() {
        val ticket = sampleTicket(status = TicketStatus.OPEN)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        val result = service.changeStatus(supportUser, ticketId, TicketStatus.IN_PROGRESS)

        assertEquals(TicketStatus.IN_PROGRESS, result.status)
        verify(auditService).log(
            eq("TICKET_STATUS_CHANGED"), eq(supportUserId), eq("TICKET"), eq(ticketId.toString()),
            any(), isNull(), isNull(), isNull(), isNull(),
        )
    }

    @Test
    fun `changeStatus publishes TICKET_RESOLVED for RESOLVED`() {
        val ticket = sampleTicket(status = TicketStatus.IN_PROGRESS)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.changeStatus(supportUser, ticketId, TicketStatus.RESOLVED)

        verify(outboxService).publish(argThat { this is DomainEvent.TicketResolved })
    }

    // --- resolvedAt ---

    @Test
    fun `resolvedAt set on status change to RESOLVED`() {
        val ticket = sampleTicket(status = TicketStatus.IN_PROGRESS)
        assertNull(ticket.resolvedAt)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.changeStatus(supportUser, ticketId, TicketStatus.RESOLVED)

        assertNotNull(ticket.resolvedAt)
    }

    @Test
    fun `resolvedAt set on status change to CLOSED`() {
        val ticket = sampleTicket(status = TicketStatus.RESOLVED)
        assertNull(ticket.resolvedAt)
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.changeStatus(supportUser, ticketId, TicketStatus.CLOSED)

        assertNotNull(ticket.resolvedAt)
    }

    @Test
    fun `resolvedAt cleared on reopen via user reply`() {
        val ticket = sampleTicket(status = TicketStatus.RESOLVED)
        ticket.resolvedAt = Instant.now()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(replyRepository.save(any<TicketReply>())).thenAnswer { inv ->
            (inv.arguments[0] as TicketReply).also { setId(it, replyId) }
        }
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.addReply(clientUser, ticketId, CreateReplyDto(message = "Still broken"))

        assertEquals(TicketStatus.OPEN, ticket.status)
        assertNull(ticket.resolvedAt)
    }

    @Test
    fun `resolvedAt cleared on reopen via staff changeStatus to OPEN`() {
        val ticket = sampleTicket(status = TicketStatus.RESOLVED)
        ticket.resolvedAt = Instant.now()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        service.changeStatus(supportUser, ticketId, TicketStatus.OPEN)

        assertNull(ticket.resolvedAt)
    }

    // --- assignTicket ---

    @Test
    fun `assignTicket sets assignee for staff user`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(userRepository.findById(supportUserId)).thenReturn(Optional.of(supportUser))
        whenever(ticketRepository.save(any<SupportTicket>())).thenAnswer { it.arguments[0] }

        val result = service.assignTicket(supportUser, ticketId, supportUserId)

        assertEquals(supportUserId, ticket.assignedTo?.id)
        assertNotNull(result)
    }

    @Test
    fun `assignTicket rejects non-staff assignee`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket))
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))

        assertThrows(IllegalArgumentException::class.java) {
            service.assignTicket(supportUser, ticketId, clientId)
        }
    }

    // --- listAllTickets ---

    @Test
    fun `listAllTickets returns sorted by status priority then updatedAt`() {
        val ticket = sampleTicket()
        whenever(ticketRepository.findAllFiltered(isNull(), isNull(), isNull(), isNull(), any()))
            .thenReturn(PageImpl(listOf(ticket)))

        val result = service.listAllTickets(null, null, null, null, 0, 50)

        assertEquals(1, result.size)
    }

    @Test
    fun `listAllTickets supports all filters`() {
        whenever(ticketRepository.findAllFiltered(
            eq(TicketStatus.OPEN), eq(TicketType.COMPLAINT), eq(clientId), eq(bookingId), any(),
        )).thenReturn(PageImpl(emptyList()))

        val result = service.listAllTickets(TicketStatus.OPEN, TicketType.COMPLAINT, clientId, bookingId, 0, 50)

        assertTrue(result.isEmpty())
        verify(ticketRepository).findAllFiltered(
            eq(TicketStatus.OPEN), eq(TicketType.COMPLAINT), eq(clientId), eq(bookingId), any(),
        )
    }

    // --- waitingFor ---

    @Test
    fun `waitingFor computed correctly for all state combinations`() {
        // OPEN + lastReplyByRole = SUPPORT → USER
        val t1 = sampleTicket(status = TicketStatus.OPEN)
        t1.lastReplyByRole = Role.SUPPORT
        val dto1 = com.qleex.support.dto.SupportTicketDto.from(t1)
        assertEquals(WaitingFor.USER, dto1.waitingFor)

        // OPEN + lastReplyByRole = CLIENT → SUPPORT
        val t2 = sampleTicket(status = TicketStatus.OPEN)
        t2.lastReplyByRole = Role.CLIENT
        val dto2 = com.qleex.support.dto.SupportTicketDto.from(t2)
        assertEquals(WaitingFor.SUPPORT, dto2.waitingFor)

        // OPEN + no reply → SUPPORT
        val t3 = sampleTicket(status = TicketStatus.OPEN)
        t3.lastReplyByRole = null
        val dto3 = com.qleex.support.dto.SupportTicketDto.from(t3)
        assertEquals(WaitingFor.SUPPORT, dto3.waitingFor)

        // RESOLVED → NONE
        val t4 = sampleTicket(status = TicketStatus.RESOLVED)
        val dto4 = com.qleex.support.dto.SupportTicketDto.from(t4)
        assertEquals(WaitingFor.NONE, dto4.waitingFor)

        // CLOSED → NONE
        val t5 = sampleTicket(status = TicketStatus.CLOSED)
        val dto5 = com.qleex.support.dto.SupportTicketDto.from(t5)
        assertEquals(WaitingFor.NONE, dto5.waitingFor)

        // IN_PROGRESS + ADMIN reply → USER
        val t6 = sampleTicket(status = TicketStatus.IN_PROGRESS)
        t6.lastReplyByRole = Role.ADMIN
        val dto6 = com.qleex.support.dto.SupportTicketDto.from(t6)
        assertEquals(WaitingFor.USER, dto6.waitingFor)
    }
}
