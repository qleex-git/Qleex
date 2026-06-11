package com.qleex.chat

import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.dto.AdminBookingChatMessageDto
import com.qleex.chat.dto.ChatMessageDto
import com.qleex.chat.dto.ChatMessagesResponseDto
import com.qleex.chat.dto.ChatThreadInfoDto
import com.qleex.chat.dto.MarkReadResultDto
import com.qleex.chat.dto.SendChatMessageDto
import com.qleex.chat.dto.UnreadCountDto
import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.entity.ChatMessage
import com.qleex.chat.entity.ChatReadCursor
import com.qleex.chat.enums.ChatMessageType
import com.qleex.chat.enums.ChatThreadStatus
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.chat.repository.ChatReadCursorRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.response.ErrorCode
import com.qleex.support.SupportTicketService
import com.qleex.support.dto.CreateTicketDto
import com.qleex.support.enums.TicketCategory
import com.qleex.support.enums.TicketSource
import com.qleex.support.enums.TicketType
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class ChatService(
    private val threadRepository: BookingChatThreadRepository,
    private val messageRepository: ChatMessageRepository,
    private val cursorRepository: ChatReadCursorRepository,
    private val bookingRepository: BookingRepository,
    private val chatPolicy: BookingChatPolicy,
    private val outboxService: OutboxService,
    private val supportTicketService: SupportTicketService,
    private val redisTemplate: StringRedisTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(ChatService::class.java)

    companion object {
        const val RATE_LIMIT_MAX = 30
        val RATE_LIMIT_WINDOW: Duration = Duration.ofHours(1)
        const val DEFAULT_PAGE_SIZE = 50
        const val MAX_PAGE_SIZE = 100
    }

    @Transactional
    fun sendMessage(user: User, bookingId: UUID, dto: SendChatMessageDto): ChatMessageDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        val now = Instant.now(clock)

        if (!chatPolicy.canWrite(user, booking, now)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }

        val trimmed = dto.message.trim()
        if (trimmed.isBlank()) {
            throw BusinessRuleException("Сообщение не может быть пустым")
        }
        if (trimmed.length > 1000) {
            throw BusinessRuleException("Сообщение слишком длинное")
        }

        val thread = getOrCreateThread(booking)

        // Idempotency check
        if (dto.clientMessageId != null) {
            val existing = messageRepository.findByThreadIdAndClientMessageId(thread.id!!, dto.clientMessageId)
            if (existing != null) {
                return toDto(existing, user)
            }
        }

        // Rate limit: Redis sliding window
        checkRateLimit(user.id!!, thread.id!!)

        val message = messageRepository.save(
            ChatMessage(
                thread = thread,
                sender = user,
                clientMessageId = dto.clientMessageId,
                messageType = ChatMessageType.TEXT,
                message = trimmed,
                createdAt = now,
            )
        )

        // Publish domain event
        val recipientId = if (booking.client.id == user.id) booking.master.user.id!! else booking.client.id!!
        val recipientTelegramChatId = if (booking.client.id == user.id) {
            booking.master.user.telegramClientChatId ?: booking.master.user.telegramMasterChatId
        } else {
            booking.client.telegramClientChatId
        }
        outboxService.publish(
            DomainEvent.ChatMessageSent(
                aggregateId = message.id!!,
                data = ChatMessageEventData(
                    messageId = message.id!!,
                    threadId = thread.id!!,
                    bookingId = bookingId,
                    senderId = user.id!!,
                    senderName = user.name ?: "Пользователь",
                    senderRole = chatPolicy.senderRole(user, booking),
                    recipientId = recipientId,
                    recipientTelegramChatId = recipientTelegramChatId,
                    messagePreview = trimmed.take(100),
                    serviceName = booking.service.name,
                    createdAt = now,
                ),
            )
        )

        return toDto(message, user)
    }

    @Transactional(readOnly = true)
    fun getMessages(user: User, bookingId: UUID, afterMessageId: UUID?, limit: Int?): ChatMessagesResponseDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (!chatPolicy.canRead(user, booking)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }

        val thread = threadRepository.findByBookingId(bookingId)
        if (thread == null) {
            val now = Instant.now(clock)
            return ChatMessagesResponseDto(
                messages = emptyList(),
                threadInfo = ChatThreadInfoDto(
                    threadId = UUID(0, 0),
                    bookingId = bookingId,
                    chatAvailable = chatPolicy.isChatAvailable(booking, now),
                    chatWritable = chatPolicy.canWrite(user, booking, now),
                    chatWritableUntil = chatPolicy.chatWritableUntil(booking),
                    chatClosed = false,
                    unreadCount = 0,
                ),
            )
        }

        val safeLimit = (limit ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
        val pageable = PageRequest.of(0, safeLimit)

        val messages = if (afterMessageId != null) {
            val cursorMsg = messageRepository.findById(afterMessageId).orElse(null)
            if (cursorMsg != null) {
                messageRepository.findAfterCursor(thread.id!!, cursorMsg.createdAt, cursorMsg.id!!, pageable)
            } else {
                messageRepository.findByThreadIdOrderByCreatedAtAscIdAsc(thread.id!!, pageable)
            }
        } else {
            messageRepository.findByThreadIdOrderByCreatedAtAscIdAsc(thread.id!!, pageable)
        }

        val now = Instant.now(clock)
        val unreadCount = getUnreadCountForThread(thread.id!!, user.id!!)

        return ChatMessagesResponseDto(
            messages = messages.map { toDto(it, user) },
            threadInfo = ChatThreadInfoDto(
                threadId = thread.id!!,
                bookingId = bookingId,
                chatAvailable = chatPolicy.isChatAvailable(booking, now),
                chatWritable = chatPolicy.canWrite(user, booking, now),
                chatWritableUntil = chatPolicy.chatWritableUntil(booking),
                chatClosed = thread.status == ChatThreadStatus.CLOSED,
                unreadCount = unreadCount,
            ),
        )
    }

    /**
     * Read-only admin view of a booking's chat — bypasses the participant check (caller must hold
     * PERM_VIEW_BOOKINGS_ADMIN and the access is audited). For dispute review / moderation only.
     */
    @Transactional(readOnly = true)
    fun getMessagesForAdmin(bookingId: UUID, limit: Int = 200): List<AdminBookingChatMessageDto> {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        val thread = threadRepository.findByBookingId(bookingId) ?: return emptyList()
        val pageable = PageRequest.of(0, limit.coerceIn(1, 500))
        val clientId = booking.client.id
        val masterUserId = booking.master.user.id
        return messageRepository.findByThreadIdWithSender(thread.id!!, pageable).map { m ->
            AdminBookingChatMessageDto(
                id = m.id!!,
                senderId = m.sender.id!!,
                senderName = m.sender.name,
                senderRole = when {
                    m.messageType == ChatMessageType.SYSTEM -> "SYSTEM"
                    m.sender.id == clientId -> "CLIENT"
                    m.sender.id == masterUserId -> "MASTER"
                    // Surface anomalies (salon staff, reassignment) rather than mislabel as MASTER.
                    else -> "UNKNOWN"
                },
                message = m.message,
                messageType = m.messageType.name,
                createdAt = m.createdAt,
            )
        }
    }

    fun getThreadInfo(user: User, bookingId: UUID): ChatThreadInfoDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (!chatPolicy.canRead(user, booking)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }

        val thread = threadRepository.findByBookingId(bookingId)
        val now = Instant.now(clock)

        return ChatThreadInfoDto(
            threadId = thread?.id ?: UUID(0, 0),
            bookingId = bookingId,
            chatAvailable = chatPolicy.isChatAvailable(booking, now),
            chatWritable = chatPolicy.canWrite(user, booking, now),
            chatWritableUntil = chatPolicy.chatWritableUntil(booking),
            chatClosed = thread?.status == ChatThreadStatus.CLOSED,
            unreadCount = if (thread != null) getUnreadCountForThread(thread.id!!, user.id!!) else 0,
        )
    }

    @Transactional
    fun markRead(user: User, bookingId: UUID): MarkReadResultDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (!chatPolicy.canRead(user, booking)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }

        val thread = threadRepository.findByBookingId(bookingId)
            ?: return MarkReadResultDto(count = 0)

        val now = Instant.now(clock)
        val existing = cursorRepository.findByThreadIdAndUserId(thread.id!!, user.id!!)
        if (existing != null) {
            existing.lastReadAt = now
            existing.updatedAt = now
            cursorRepository.save(existing)
        } else {
            // F31: same user on two devices both miss the cursor row, both
            // reach save, second hits the `chat_read_cursors_pkey` (composite
            // PK on thread_id + user_id) and fails with 500. Catch + re-read
            // the winning row and bump its `lastReadAt` if newer.
            try {
                cursorRepository.save(ChatReadCursor(threadId = thread.id!!, userId = user.id!!, lastReadAt = now, updatedAt = now))
            } catch (_: org.springframework.dao.DataIntegrityViolationException) {
                val winner = cursorRepository.findByThreadIdAndUserId(thread.id!!, user.id!!)
                if (winner != null && winner.lastReadAt.isBefore(now)) {
                    winner.lastReadAt = now
                    winner.updatedAt = now
                    cursorRepository.save(winner)
                }
            }
        }

        return MarkReadResultDto(count = 0)
    }

    fun getUnreadCount(user: User, bookingId: UUID): UnreadCountDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (!chatPolicy.canRead(user, booking)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }

        val thread = threadRepository.findByBookingId(bookingId)
            ?: return UnreadCountDto(count = 0)

        return UnreadCountDto(count = getUnreadCountForThread(thread.id!!, user.id!!))
    }

    fun getUnreadCountForBookings(userId: UUID, bookingIds: List<UUID>): Map<UUID, Int> {
        if (bookingIds.isEmpty()) return emptyMap()
        val threads = threadRepository.findAllByBookingIdIn(bookingIds)
        if (threads.isEmpty()) return emptyMap()

        val threadIdToBookingId = threads.associate { it.id!! to it.booking.id!! }
        val threadIds = threads.map { it.id!! }
        val cursors = cursorRepository.findAllByThreadIdInAndUserId(threadIds, userId)
        val cursorMap = cursors.associateBy { it.threadId }

        val result = mutableMapOf<UUID, Int>()
        for (thread in threads) {
            val cursor = cursorMap[thread.id!!]
            val lastReadAt = cursor?.lastReadAt ?: Instant.EPOCH
            val count = messageRepository.countUnreadAfterCursor(thread.id!!, userId, lastReadAt)
            if (count > 0) {
                result[threadIdToBookingId[thread.id!!]!!] = count
            }
        }
        return result
    }

    @Transactional
    fun reportMessage(user: User, bookingId: UUID, messageId: UUID) {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (!chatPolicy.canRead(user, booking)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }

        val thread = threadRepository.findByBookingId(bookingId)
            ?: throw NotFoundException("Тема чата не найдена")

        val message = messageRepository.findById(messageId)
            .orElseThrow { NotFoundException("Сообщение не найдено") }

        if (message.thread.id != thread.id) {
            throw NotFoundException("Сообщение не найдено")
        }

        if (message.sender.id == user.id) {
            throw BusinessRuleException("Нельзя пожаловаться на своё сообщение")
        }

        val snapshot = buildReportSnapshot(message, booking)
        supportTicketService.createTicket(
            user,
            CreateTicketDto(
                type = TicketType.COMPLAINT,
                bookingId = bookingId,
                message = snapshot,
                category = TicketCategory.SAFETY,
                source = TicketSource.BOOKING_DETAIL,
            ),
        )
    }

    private fun getOrCreateThread(booking: com.qleex.bookings.entity.Booking): BookingChatThread {
        // F26: TOCTOU race. Two concurrent first-messages on the same booking
        // both see `null` from `findByBookingId` and both `save` — the second
        // hit `booking_chat_threads_booking_id_key` UNIQUE and bubbles a 500.
        // Re-read after the constraint fires; the winner's row is now visible.
        threadRepository.findByBookingId(booking.id!!)?.let { return it }
        return try {
            threadRepository.save(
                BookingChatThread(booking = booking, openedAt = Instant.now(clock), createdAt = Instant.now(clock)),
            )
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            // Loser of the race — the winner already committed; re-read to return their row.
            threadRepository.findByBookingId(booking.id!!)
                ?: throw e // should not happen: the constraint fired but the row is gone
        }
    }

    private fun getUnreadCountForThread(threadId: UUID, userId: UUID): Int {
        val cursor = cursorRepository.findByThreadIdAndUserId(threadId, userId)
        val lastReadAt = cursor?.lastReadAt ?: Instant.EPOCH
        return messageRepository.countUnreadAfterCursor(threadId, userId, lastReadAt)
    }

    private fun checkRateLimit(userId: UUID, threadId: UUID) {
        val key = "chat:rate:$threadId:$userId"
        try {
            val count = redisTemplate.opsForValue().increment(key) ?: 1
            if (count == 1L) {
                redisTemplate.expire(key, RATE_LIMIT_WINDOW)
            }
            if (count > RATE_LIMIT_MAX) {
                throw BusinessRuleException("Слишком много сообщений, попробуйте позже", ErrorCode.RATE_LIMITED)
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (e: Exception) {
            log.warn("Redis rate limit check failed, allowing message: {}", e.message)
        }
    }

    private fun toDto(message: ChatMessage, viewer: User): ChatMessageDto {
        val senderRole = if (message.thread.booking.client.id == message.sender.id) "CLIENT" else "MASTER"
        return ChatMessageDto(
            id = message.id!!,
            senderId = message.sender.id!!,
            senderName = message.sender.name,
            senderRole = senderRole,
            isMe = message.sender.id == viewer.id,
            message = message.message,
            messageType = message.messageType.name,
            createdAt = message.createdAt,
        )
    }

    private fun buildReportSnapshot(message: ChatMessage, booking: com.qleex.bookings.entity.Booking): String = """[Жалоба на сообщение в чате]
Бронирование: ${booking.id}
Услуга: ${booking.service.name}
Отправитель: ${message.sender.name ?: "ID ${message.sender.id}"}
Сообщение: "${message.message}"
Отправлено: ${message.createdAt}"""
}
