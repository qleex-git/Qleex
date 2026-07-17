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
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.support.dto.CreateReplyDto
import com.qleex.support.dto.CreateTicketDto
import com.qleex.support.dto.SupportTicketDto
import com.qleex.support.dto.TicketBookingSummaryDto
import com.qleex.support.dto.TicketDetailDto
import com.qleex.support.dto.TicketReplyDto
import com.qleex.support.entity.SupportTicket
import com.qleex.support.entity.TicketReply
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketStatus
import com.qleex.support.enums.TicketType
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.support.repository.TicketReplyRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

@Service
class SupportTicketService(
    private val ticketRepository: SupportTicketRepository,
    private val replyRepository: TicketReplyRepository,
    private val ticketRatingRepository: com.qleex.support.repository.TicketRatingRepository,
    private val bookingRepository: BookingRepository,
    private val userRepository: com.qleex.users.repository.UserRepository,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
    private val identityRepository: UserAuthIdentityRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    @Value("\${app.support.ticket-cta-base:https://support.qleex.com/tickets}")
    private val ticketCtaBase: String,
    // Config-driven abuse guards (were hardcoded inline). Tunable without a redeploy, and
    // consistent with every other rate-limit-shaped constant living in config.
    @Value("\${app.support.rate-limit.tickets-per-hour:5}")
    private val ticketsPerHour: Long = 5,
    @Value("\${app.support.rate-limit.replies-per-hour:20}")
    private val repliesPerHour: Long = 20,
    // Trailing-default (test fixtures unaffected). Resolves the pair-chat thread a bookingless
    // complaint targets so chat retention can protect the reported message until the ticket closes.
    private val chatThreadRepository: com.qleex.chat.repository.BookingChatThreadRepository? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)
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
        require(trimmedMessage.isNotBlank()) { "Сообщение не может быть пустым" }

        // A complaint targets EITHER a booking OR a pair-chat thread (bookingless). Resolve + verify
        // the author is a participant of whichever was supplied.
        var thread: com.qleex.chat.entity.BookingChatThread? = null
        val booking: Booking? = if (dto.type == TicketType.COMPLAINT) {
            require(dto.bookingId != null || dto.threadId != null) { "bookingId или threadId обязателен для жалоб" }
            if (dto.bookingId != null) {
                val b = bookingRepository.findById(dto.bookingId)
                    .orElseThrow { NotFoundException("Запись не найдена") }
                if (b.client.id != user.id && b.master.user.id != user.id) {
                    throw NotFoundException("Запись не найдена")
                }
                b
            } else {
                // A null repo here is a Spring-wiring bug, not a missing thread — fail loud, don't 404.
                val repo = requireNotNull(chatThreadRepository) {
                    "chatThreadRepository required for a thread-targeted COMPLAINT — check wiring"
                }
                val t = repo.findById(dto.threadId!!).orElseThrow { NotFoundException("Тема чата не найдена") }
                val (m, c) = t.participants()
                if (user.id != m && user.id != c) throw NotFoundException("Тема чата не найдена")
                thread = t
                null
            }
        } else {
            dto.bookingId?.let { bookingRepository.findById(it).orElse(null) }
        }

        val now = Instant.now(clock)
        val ticket = ticketRepository.save(
            SupportTicket(
                author = user,
                booking = booking,
                thread = thread,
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
            objectMapper.writeValueAsString(
                mapOf(
                    "type" to dto.type,
                    "category" to dto.effectiveCategory,
                    "severity" to dto.effectiveSeverity,
                    "source" to dto.effectiveSource,
                ),
            ),
        )

        publishTicketEvent(DomainEvent.TicketCreated(ticket.id!!, buildEventData(ticket)))

        // Notify staff inbox when a new ticket lands at elevated severity.
        // Wires ticket-new-urgent-support (previously a dead send path).
        if (dto.effectiveSeverity in elevatedSeverities) {
            notifyStaffOfNewUrgentTicket(ticket, customerName = user.name ?: "Клиент")
        }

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
        if (ticket.author.id != user.id && !isStaff) throw NotFoundException("Тикет не найден")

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
        require(trimmedMessage.isNotBlank()) { "Сообщение не может быть пустым" }

        val ticket = findTicketOrThrow(ticketId)
        val isStaff = user.role in listOf(Role.SUPPORT, Role.ADMIN)
        if (ticket.author.id != user.id && !isStaff) throw NotFoundException("Тикет не найден")
        if (ticket.status == TicketStatus.CLOSED) throw BusinessRuleException("Невозможно ответить на закрытый тикет")

        val isInternal = dto.effectiveIsInternal && isStaff

        val reply = replyRepository.save(
            TicketReply(
                ticket = ticket, author = user, message = trimmedMessage, isInternal = isInternal,
            )
        )

        ticket.replyCount++
        ticket.updatedAt = Instant.now(clock)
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
            // Notify staff when the customer replies on a ticket that already
            // has an assignee. Wires ticket-customer-replied-support.
            if (!isStaff) {
                notifyStaffOfCustomerReply(ticket)
            }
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
        ticket.updatedAt = Instant.now(clock)

        // Lifecycle timestamps
        when (newStatus) {
            TicketStatus.RESOLVED, TicketStatus.CLOSED -> ticket.resolvedAt = Instant.now(clock)
            TicketStatus.OPEN -> if (oldStatus == TicketStatus.RESOLVED) ticket.resolvedAt = null
            else -> {}
        }

        ticketRepository.save(ticket)

        auditService.log(
            "TICKET_STATUS_CHANGED", user.id, "TICKET", ticketId.toString(),
            objectMapper.writeValueAsString(
                mapOf("oldStatus" to oldStatus, "newStatus" to newStatus),
            ),
        )

        if (newStatus == TicketStatus.RESOLVED) {
            publishTicketEvent(DomainEvent.TicketResolved(ticket.id!!, buildEventData(ticket)))
        }

        return SupportTicketDto.from(ticket)
    }

    @Transactional
    fun assignTicket(actor: User, ticketId: UUID, assigneeId: UUID?): SupportTicketDto {
        val ticket = findTicketOrThrow(ticketId)
        val previousAssigneeId = ticket.assignedTo?.id
        ticket.assignedTo = if (assigneeId != null) {
            val user = userRepository.findById(assigneeId)
                .orElseThrow { NotFoundException("Пользователь не найден: $assigneeId") }
            require(user.role in listOf(Role.SUPPORT, Role.ADMIN, Role.SUPER_ADMIN)) {
                "Назначаемый должен быть сотрудником"
            }
            user
        } else {
            null
        }
        ticket.updatedAt = Instant.now(clock)
        ticketRepository.save(ticket)
        auditService.log(
            "TICKET_ASSIGNED", actor.id, "TICKET", ticketId.toString(),
            objectMapper.writeValueAsString(
                mapOf("assignedTo" to assigneeId, "previousAssignee" to previousAssigneeId),
            ),
        )
        // Notify the new assignee — wires ticket-assigned-support. Only fires
        // on a transition (no email when re-saving an unchanged assignment).
        if (assigneeId != null && assigneeId != previousAssigneeId) {
            notifyAssigneeOfNewAssignment(ticket, actor)
        }
        return SupportTicketDto.from(ticket)
    }

    /**
     * CSAT: the ticket author rates a resolved/closed ticket once. Author-only + resolved-only +
     * one-per-ticket are all enforced here; never trust the client.
     */
    @org.springframework.transaction.annotation.Transactional
    fun rateTicket(user: User, ticketId: UUID, dto: com.qleex.support.dto.RateTicketDto) {
        val ticket = findTicketOrThrow(ticketId)
        if (ticket.author.id != user.id) {
            throw org.springframework.security.access.AccessDeniedException("Можно оценивать только свои тикеты")
        }
        if (ticket.status != TicketStatus.RESOLVED && ticket.status != TicketStatus.CLOSED) {
            throw BusinessRuleException("Оценить можно только решённый тикет")
        }
        if (ticketRatingRepository.existsByTicketId(ticketId)) {
            throw BusinessRuleException("Тикет уже оценён")
        }
        try {
            ticketRatingRepository.saveAndFlush(
                com.qleex.support.entity.TicketRating(
                    ticket = ticket, user = user, score = dto.score,
                    comment = com.qleex.common.TextNormalizer.normalizeOrNull(dto.comment, 1000),
                    createdAt = Instant.now(clock),
                ),
            )
        } catch (_: org.springframework.dao.DataIntegrityViolationException) {
            // Concurrent double-rate raced past existsByTicketId; UNIQUE(ticket_id) is the real
            // guard — surface a clean 409 instead of a 500.
            throw BusinessRuleException("Тикет уже оценён")
        }
        auditService.log("TICKET_RATED", user.id, "TICKET", ticketId.toString())
    }

    // --- Helpers ---

    private fun findTicketOrThrow(ticketId: UUID): SupportTicket =
        ticketRepository.findById(ticketId).orElseThrow { NotFoundException("Тикет не найден") }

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
                .addLimit(Bandwidth.builder().capacity(ticketsPerHour).refillGreedy(ticketsPerHour, Duration.ofHours(1)).build())
                .build()
        }!!
        if (!bucket.tryConsume(1)) throw BusinessRuleException("Слишком много тикетов, попробуйте позже")
    }

    private fun checkReplyRateLimit(userId: UUID) {
        val bucket = replyBuckets.get(userId) {
            Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(repliesPerHour).refillGreedy(repliesPerHour, Duration.ofHours(1)).build())
                .build()
        }!!
        if (!bucket.tryConsume(1)) throw BusinessRuleException("Слишком много ответов, попробуйте позже")
    }

    // ─── Notification wiring (2026-05-24) ──────────────────────────────
    //
    // These three send paths were previously dead code in
    // LifecycleEmailService — the templates existed and were tested by the
    // pilot smoke harness, but no caller fired them. Wired here best-effort:
    // any send failure logs + continues (matches the runCatching pattern
    // used elsewhere in the codebase for non-critical transactional sends).

    private val elevatedSeverities = setOf(TicketSeverity.URGENT, TicketSeverity.SAFETY)

    /**
     * Look up the first verified email identity for a user. Returns null
     * (rather than throwing) so the notification path stays best-effort —
     * an assignee without a verified email gets no notification but the
     * core operation succeeds.
     */
    private fun verifiedEmail(userId: UUID): String? =
        identityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId

    private fun ticketCtaUrl(ticketId: UUID): String =
        "${ticketCtaBase.trimEnd('/')}/$ticketId"

    private fun notifyAssigneeOfNewAssignment(ticket: SupportTicket, actor: User) {
        val assignee = ticket.assignedTo ?: return
        val email = verifiedEmail(assignee.id!!) ?: run {
            log.warn("ticket-assigned: assignee {} has no verified email; notification skipped", assignee.id)
            return
        }
        runCatching {
            lifecycleEmailService.sendTicketAssigned(
                to = email,
                locale = assignee.preferredLanguage.toLocale(),
                ticketId = ticket.id.toString(),
                ticketSubject = ticket.subject ?: ticket.category.name,
                ticketCategory = ticket.category.name,
                ticketSeverity = ticket.severity.name,
                assignedBy = actor.name ?: "support",
                ctaUrl = ticketCtaUrl(ticket.id!!),
            )
        }.onFailure { ex ->
            // Phase A3 — mask email PII per 152-ФЗ.
            log.warn(
                "ticket-assigned: send to {} failed: {}",
                com.qleex.notifications.contact.PiiMasker.maskEmail(email),
                ex.message,
            )
        }
    }

    private fun notifyStaffOfNewUrgentTicket(ticket: SupportTicket, customerName: String) {
        val recipients = userRepository.findByRoleIn(listOf(Role.SUPPORT, Role.SUPER_ADMIN))
            .mapNotNull { user ->
                val email = verifiedEmail(user.id!!) ?: return@mapNotNull null
                email to user.preferredLanguage.toLocale()
            }
        if (recipients.isEmpty()) {
            log.warn("ticket-new-urgent: no SUPPORT or SUPER_ADMIN with verified email; notification dropped")
            return
        }
        for ((email, locale) in recipients) {
            runCatching {
                lifecycleEmailService.sendTicketNewUrgent(
                    to = email,
                    locale = locale,
                    ticketId = ticket.id.toString(),
                    ticketSubject = ticket.subject ?: ticket.category.name,
                    ticketCategory = ticket.category.name,
                    ticketSeverity = ticket.severity.name,
                    customerName = customerName,
                    ctaUrl = ticketCtaUrl(ticket.id!!),
                )
            }.onFailure { ex ->
                // Phase A3 — mask email PII per 152-ФЗ.
                log.warn(
                    "ticket-new-urgent: send to {} failed: {}",
                    com.qleex.notifications.contact.PiiMasker.maskEmail(email),
                    ex.message,
                )
            }
        }
    }

    private fun notifyStaffOfCustomerReply(ticket: SupportTicket) {
        // Send to the assignee if set; else broadcast to all SUPPORT staff.
        // Skipping unassigned tickets entirely would drop the signal — the
        // TicketDigestScheduler picks them up next morning, but a same-day
        // ack is better.
        val recipients: List<Pair<String, java.util.Locale>> = ticket.assignedTo?.let { assignee ->
            verifiedEmail(assignee.id!!)?.let {
                listOf(it to assignee.preferredLanguage.toLocale())
            } ?: emptyList()
        } ?: userRepository.findByRoleIn(listOf(Role.SUPPORT, Role.SUPER_ADMIN))
            .mapNotNull { user ->
                val email = verifiedEmail(user.id!!) ?: return@mapNotNull null
                email to user.preferredLanguage.toLocale()
            }

        if (recipients.isEmpty()) {
            log.warn("ticket-customer-replied: no recipient for ticket {}; notification dropped", ticket.id)
            return
        }
        val customerName = ticket.author.name ?: "Клиент"
        for ((email, locale) in recipients) {
            runCatching {
                lifecycleEmailService.sendTicketCustomerReplied(
                    to = email,
                    locale = locale,
                    ticketId = ticket.id.toString(),
                    ticketSubject = ticket.subject ?: ticket.category.name,
                    customerName = customerName,
                    ctaUrl = ticketCtaUrl(ticket.id!!),
                )
            }.onFailure { ex ->
                // Phase A3 — mask email PII per 152-ФЗ.
                log.warn(
                    "ticket-customer-replied: send to {} failed: {}",
                    com.qleex.notifications.contact.PiiMasker.maskEmail(email),
                    ex.message,
                )
            }
        }
    }
}
