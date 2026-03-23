package com.qleex.support

import com.github.benmanes.caffeine.cache.Caffeine
import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.outbox.TicketEventData
import com.qleex.support.dto.CreateReplyDto
import com.qleex.support.dto.CreateTicketDto
import com.qleex.support.dto.SupportTicketDto
import com.qleex.support.dto.TicketBookingSummaryDto
import com.qleex.support.dto.TicketDetailDto
import com.qleex.support.dto.TicketReplyDto
import com.qleex.support.entity.SupportTicket
import com.qleex.support.entity.TicketReply
import com.qleex.support.enums.TicketStatus
import com.qleex.support.enums.TicketType
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.support.repository.TicketReplyRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

@Service
class SupportTicketService(
    private val ticketRepository: SupportTicketRepository,
    private val replyRepository: TicketReplyRepository,
    private val bookingRepository: BookingRepository,
    private val userRepository: com.qleex.users.repository.UserRepository,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
) {
    private val createBuckets = Caffeine.newBuilder()
        .maximumSize(10_000).expireAfterAccess(2, TimeUnit.HOURS)
        .build<UUID, Bucket>()

    private val replyBuckets = Caffeine.newBuilder()
        .maximumSize(10_000).expireAfterAccess(2, TimeUnit.HOURS)
        .build<UUID, Bucket>()

    @Transactional
    fun createTicket(user: User, dto: CreateTicketDto): TicketDetailDto {
        checkCreateRateLimit(user.id!!)
        val trimmedMessage = dto.message.trim()
        require(trimmedMessage.isNotBlank()) { "Message cannot be blank" }

        val booking: Booking? = if (dto.type == TicketType.COMPLAINT) {
            requireNotNull(dto.bookingId) { "bookingId is required for complaints" }
            val b = bookingRepository.findById(dto.bookingId)
                .orElseThrow { NotFoundException("Booking not found") }
            if (b.client.id != user.id && b.master.user.id != user.id) {
                throw NotFoundException("Booking not found")
            }
            b
        } else {
            dto.bookingId?.let { bookingRepository.findById(it).orElse(null) }
        }

        val now = Instant.now()
        val ticket = ticketRepository.save(
            SupportTicket(
                author = user,
                booking = booking,
                type = dto.type,
                category = dto.effectiveCategory,
                severity = dto.effectiveSeverity,
                source = dto.effectiveSource,
                subject = dto.subject?.trim(),
                replyCount = 1,
                lastReplyAt = now,
                lastReplyPreview = trimmedMessage.take(100),
                lastReplyByRole = user.role,
                updatedAt = now,
            )
        )

        val reply = replyRepository.save(
            TicketReply(
                ticket = ticket, author = user, message = trimmedMessage,
            )
        )

        auditService.log(
            "TICKET_CREATED", user.id, "TICKET", ticket.id.toString(),
            """{"type":"${dto.type}","category":"${dto.effectiveCategory}","severity":"${dto.effectiveSeverity}","source":"${dto.effectiveSource}"}""",
        )

        publishTicketEvent(DomainEvent.TicketCreated(ticket.id!!, buildEventData(ticket)))

        return buildDetailDto(ticket, listOf(reply))
    }

    fun listMyTickets(user: User, status: TicketStatus?, page: Int, size: Int): List<SupportTicketDto> {
        val pageable = PageRequest.of(page, size.coerceAtMost(50), Sort.by(Sort.Direction.DESC, "updatedAt"))
        val tickets = if (status != null) {
            ticketRepository.findAllByAuthorIdAndStatusInOrderByUpdatedAtDesc(user.id!!, listOf(status), pageable)
        } else {
            ticketRepository.findAllByAuthorIdOrderByUpdatedAtDesc(user.id!!, pageable)
        }
        return tickets.content.map { SupportTicketDto.from(it) }
    }

    @Transactional
    fun getTicketDetail(user: User, ticketId: UUID): TicketDetailDto {
        val ticket = findTicketOrThrow(ticketId)
        val isStaff = user.role in listOf(Role.SUPPORT, Role.ADMIN)
        if (ticket.author.id != user.id && !isStaff) throw NotFoundException("Ticket not found")

        if (!isStaff && ticket.hasUnreadStaffReply) {
            ticket.hasUnreadStaffReply = false
            ticketRepository.save(ticket)
        }

        val replies = if (isStaff) {
            replyRepository.findAllByTicketIdOrderByCreatedAtAsc(ticketId)
        } else {
            replyRepository.findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(ticketId)
        }
        return buildDetailDto(ticket, replies)
    }

    @Transactional
    fun addReply(user: User, ticketId: UUID, dto: CreateReplyDto): TicketReplyDto {
        checkReplyRateLimit(user.id!!)
        val trimmedMessage = dto.message.trim()
        require(trimmedMessage.isNotBlank()) { "Message cannot be blank" }

        val ticket = findTicketOrThrow(ticketId)
        val isStaff = user.role in listOf(Role.SUPPORT, Role.ADMIN)
        if (ticket.author.id != user.id && !isStaff) throw NotFoundException("Ticket not found")
        if (ticket.status == TicketStatus.CLOSED) throw BusinessRuleException("Cannot reply to a closed ticket")

        val isInternal = dto.effectiveIsInternal && isStaff

        val reply = replyRepository.save(
            TicketReply(
                ticket = ticket, author = user, message = trimmedMessage, isInternal = isInternal,
            )
        )

        ticket.replyCount++
        ticket.updatedAt = Instant.now()
        if (!isInternal) {
            ticket.lastReplyAt = reply.createdAt
            ticket.lastReplyPreview = trimmedMessage.take(100)
            ticket.lastReplyByRole = user.role
        }

        // Set firstReplyAt on first non-internal staff reply (immutable once set)
        if (isStaff && !isInternal && ticket.firstReplyAt == null && user.id != ticket.author.id) {
            ticket.firstReplyAt = reply.createdAt
        }

        // Auto-transitions
        if (isStaff && !isInternal && ticket.status == TicketStatus.OPEN) {
            ticket.status = TicketStatus.IN_PROGRESS
        } else if (!isStaff && ticket.status == TicketStatus.RESOLVED) {
            ticket.status = TicketStatus.OPEN
            ticket.resolvedAt = null
            publishTicketEvent(DomainEvent.TicketReopened(ticket.id!!, buildEventData(ticket)))
        }

        // Unread tracking
        if (isStaff && !isInternal) ticket.hasUnreadStaffReply = true
        if (!isStaff) ticket.hasUnreadStaffReply = false

        ticketRepository.save(ticket)

        if (!isInternal) {
            publishTicketEvent(DomainEvent.TicketReplyAdded(ticket.id!!, buildEventData(ticket)))
        }

        return TicketReplyDto.from(reply)
    }

    // --- Support/Admin methods ---

    fun listAllTickets(
        status: TicketStatus?, type: TicketType?, authorId: UUID?, bookingId: UUID?, page: Int, size: Int,
    ): List<SupportTicketDto> {
        val pageable = PageRequest.of(page, size.coerceAtMost(100))
        return ticketRepository.findAllFiltered(status, type, authorId, bookingId, pageable)
            .content.map { SupportTicketDto.from(it) }
    }

    @Transactional
    fun changeStatus(user: User, ticketId: UUID, newStatus: TicketStatus): SupportTicketDto {
        val ticket = findTicketOrThrow(ticketId)
        val oldStatus = ticket.status
        ticket.status = newStatus
        ticket.updatedAt = Instant.now()

        // Lifecycle timestamps
        when (newStatus) {
            TicketStatus.RESOLVED, TicketStatus.CLOSED -> ticket.resolvedAt = Instant.now()
            TicketStatus.OPEN -> if (oldStatus == TicketStatus.RESOLVED) ticket.resolvedAt = null
            else -> {}
        }

        ticketRepository.save(ticket)

        auditService.log(
            "TICKET_STATUS_CHANGED", user.id, "TICKET", ticketId.toString(),
            """{"oldStatus":"$oldStatus","newStatus":"$newStatus"}""",
        )

        if (newStatus == TicketStatus.RESOLVED) {
            publishTicketEvent(DomainEvent.TicketResolved(ticket.id!!, buildEventData(ticket)))
        }

        return SupportTicketDto.from(ticket)
    }

    fun assignTicket(ticketId: UUID, assigneeId: UUID?): SupportTicketDto {
        val ticket = findTicketOrThrow(ticketId)
        ticket.assignedTo = if (assigneeId != null) {
            val user = userRepository.findById(assigneeId)
                .orElseThrow { NotFoundException("User not found: $assigneeId") }
            require(user.role in listOf(Role.SUPPORT, Role.ADMIN, Role.SUPER_ADMIN)) {
                "Assignee must be staff"
            }
            user
        } else {
            null
        }
        ticket.updatedAt = Instant.now()
        ticketRepository.save(ticket)
        return SupportTicketDto.from(ticket)
    }

    // --- Helpers ---

    private fun findTicketOrThrow(ticketId: UUID): SupportTicket =
        ticketRepository.findById(ticketId).orElseThrow { NotFoundException("Ticket not found") }

    private fun buildDetailDto(ticket: SupportTicket, replies: List<TicketReply>): TicketDetailDto {
        val bookingSummary = if (ticket.booking != null) TicketBookingSummaryDto.from(ticket.booking!!) else null
        return TicketDetailDto(
            ticket = SupportTicketDto.from(ticket),
            replies = replies.map { TicketReplyDto.from(it) },
            booking = bookingSummary,
        )
    }

    private fun buildEventData(ticket: SupportTicket) = TicketEventData(
        ticketId = ticket.id!!,
        authorId = ticket.author.id!!,
        authorRole = ticket.author.role,
        type = ticket.type,
        category = ticket.category,
        severity = ticket.severity,
        subject = ticket.subject,
    )

    private fun publishTicketEvent(event: DomainEvent) = outboxService.publish(event)

    private fun checkCreateRateLimit(userId: UUID) {
        val bucket = createBuckets.get(userId) {
            Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofHours(1)).build())
                .build()
        }!!
        if (!bucket.tryConsume(1)) throw BusinessRuleException("Too many tickets, please try later")
    }

    private fun checkReplyRateLimit(userId: UUID) {
        val bucket = replyBuckets.get(userId) {
            Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(20).refillGreedy(20, Duration.ofHours(1)).build())
                .build()
        }!!
        if (!bucket.tryConsume(1)) throw BusinessRuleException("Too many replies, please try later")
    }
}
