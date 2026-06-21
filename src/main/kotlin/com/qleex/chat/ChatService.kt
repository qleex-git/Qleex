package com.qleex.chat

import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.dto.AdminBookingChatMessageDto
import com.qleex.chat.dto.ChatInboxPageDto
import com.qleex.chat.dto.ChatInboxRowDto
import com.qleex.chat.dto.ChatUnreadTotalDto
import com.qleex.chat.dto.ChatMessageDto
import com.qleex.chat.dto.ChatMessagesResponseDto
import com.qleex.chat.dto.ChatThreadInfoDto
import com.qleex.chat.dto.MarkReadResultDto
import com.qleex.chat.dto.OpenDirectChatResultDto
import com.qleex.chat.dto.SendChatMessageDto
import com.qleex.chat.dto.UnreadCountDto
import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.entity.ChatMessage
import com.qleex.chat.entity.ChatReadCursor
import com.qleex.chat.enums.ChatMessageType
import com.qleex.chat.enums.ChatMessageVisibility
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
    private val storageService: com.qleex.storage.StorageService,
    private val prefRepository: com.qleex.chat.entity.ChatThreadPrefRepository,
    private val clock: Clock,
    // Optional (no-op when realtime is off). Trailing-default so existing constructions/tests
    // don't need to pass it. Used to push a live read-receipt to the message author.
    private val realtimePublisher: com.qleex.chat.ws.ChatRealtimePublisher? = null,
    // Optional (trailing-default for test fixtures). Records master chat-reply latency (A).
    private val masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository? = null,
    // Optional (trailing-default). Pair-level block gate (D).
    private val chatBlockService: com.qleex.chat.block.ChatBlockService? = null,
    // Pair-chat (bookingless relationship threads). All trailing-default so existing
    // constructions/tests are unaffected; the relationship paths require them present.
    private val pairChatFlag: PairChatFeatureFlag? = null,
    private val relationshipChatPolicy: RelationshipChatPolicy? = null,
    private val auditService: com.qleex.audit.AuditService? = null,
    private val userRepository: com.qleex.users.repository.UserRepository? = null,
    // Optional (trailing-default for test fixtures). Pair-chat observability counters.
    private val meterRegistry: io.micrometer.core.instrument.MeterRegistry? = null,
) {
    private val log = LoggerFactory.getLogger(ChatService::class.java)

    companion object {
        const val RATE_LIMIT_MAX = 30
        val RATE_LIMIT_WINDOW: Duration = Duration.ofHours(1)
        const val DEFAULT_PAGE_SIZE = 50
        const val MAX_PAGE_SIZE = 100
        // Bounded inbox fetch; in-service search/filter/sort runs over this set. MVP-sized.
        const val INBOX_FETCH_CAP = 500
        val IMAGE_CONTENT_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
        // Replies later than this are excluded from the responsiveness signal (night/away ≠ slow).
        const val MAX_RESPONSE_MINUTES = 1440L
    }

    /**
     * Record the master's chat-reply latency: minutes from the client's last message to this reply.
     * Only counts a master reply directly following a client message; ignores own-follow-ups, the
     * first message, and replies > 24h (cap). Scoped UPDATE — no full-profile dirty flush.
     */
    private fun recordChatResponseTime(
        booking: com.qleex.bookings.entity.Booking,
        sender: User,
        prevSenderId: UUID?,
        prevAt: Instant?,
        now: Instant,
    ) {
        val repo = masterProfileRepository ?: return
        if (booking.master.user.id != sender.id) return // only the master's replies
        if (prevSenderId == null || prevSenderId != booking.client.id || prevAt == null) return
        val deltaMin = Duration.between(prevAt, now).toMinutes()
        if (deltaMin < 0 || deltaMin > MAX_RESPONSE_MINUTES) return
        val master = booking.master
        val oldCount = master.chatResponseCount
        val newAvg = ((master.chatResponseAvgMinutes ?: 0.0) * oldCount + deltaMin) / (oldCount + 1)
        master.id?.let { repo.updateChatResponseStats(it, newAvg, oldCount + 1) }
    }

    @Transactional
    fun sendMessage(user: User, bookingId: UUID, dto: SendChatMessageDto): ChatMessageDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        val now = Instant.now(clock)

        if (!chatPolicy.canWrite(user, booking, now)) {
            throw AccessDeniedException("Чат недоступен для этой записи")
        }
        // D — pair-level block: neither side can send once either has blocked the other.
        if (isPairBlocked(booking)) {
            throw BusinessRuleException("Сообщения в этом чате заблокированы")
        }
        // Validate content BEFORE creating a thread (preserves the original ordering).
        val v = validateMessageContent(user, dto)

        val thread = getOrCreateThread(booking)
        val recipientId = if (booking.client.id == user.id) booking.master.user.id!! else booking.client.id!!
        val recipientTelegramChatId = if (booking.client.id == user.id) {
            booking.master.user.telegramClientChatId ?: booking.master.user.telegramMasterChatId
        } else {
            booking.client.telegramClientChatId
        }
        return sendIntoThread(
            thread, user, dto, v, now,
            recipientId = recipientId,
            recipientTelegramChatId = recipientTelegramChatId,
            senderRole = chatPolicy.senderRole(user, booking),
            bookingId = bookingId,
            serviceName = booking.service.name,
            responseTimeBooking = booking,
        )
    }

    /** Validate message text/attachment. Shared by booking + relationship send. */
    private data class ValidatedMessage(val trimmed: String, val attachmentKey: String?, val hasAttachment: Boolean)

    private fun validateMessageContent(sender: User, dto: SendChatMessageDto): ValidatedMessage {
        val trimmed = dto.message.trim()
        val attachmentKey = dto.attachmentObjectKey?.trim()?.takeIf { it.isNotEmpty() }
        val hasAttachment = attachmentKey != null
        if (!hasAttachment && trimmed.isBlank()) throw BusinessRuleException("Сообщение не может быть пустым")
        if (trimmed.length > 1000) throw BusinessRuleException("Сообщение слишком длинное")
        if (hasAttachment) {
            // Ownership: the key must be the sender's own chat-scoped object (matches the
            // prefix UploadController mints for purpose=chat).
            if (!attachmentKey!!.startsWith("chat/original/${sender.id!!}/")) {
                throw BusinessRuleException("Недопустимое вложение")
            }
            if (dto.attachmentContentType?.lowercase()?.trim() !in IMAGE_CONTENT_TYPES) {
                throw BusinessRuleException("Допускаются только изображения")
            }
        }
        return ValidatedMessage(trimmed, attachmentKey, hasAttachment)
    }

    /**
     * Validate → idempotency → rate-limit → persist → response-time → touch denorm → publish, shared
     * by the booking and relationship send paths. `responseTimeBooking` non-null only for booking
     * threads (records the master's reply latency before the denorm cache is overwritten);
     * `bookingId`/`serviceName` are null for relationship threads.
     */
    private fun sendIntoThread(
        thread: BookingChatThread, sender: User, dto: SendChatMessageDto, v: ValidatedMessage, now: Instant,
        recipientId: UUID, recipientTelegramChatId: Long?, senderRole: String,
        bookingId: UUID?, serviceName: String?, responseTimeBooking: com.qleex.bookings.entity.Booking?,
    ): ChatMessageDto {
        if (dto.clientMessageId != null) {
            messageRepository.findByThreadIdAndClientMessageId(thread.id!!, dto.clientMessageId)?.let { return toDto(it, sender) }
        }
        checkRateLimit(sender.id!!, thread.id!!)

        val message = messageRepository.save(
            ChatMessage(
                thread = thread,
                sender = sender,
                clientMessageId = dto.clientMessageId,
                messageType = if (v.hasAttachment) ChatMessageType.IMAGE else ChatMessageType.TEXT,
                message = v.trimmed,
                attachmentObjectKey = v.attachmentKey,
                attachmentContentType = if (v.hasAttachment) dto.attachmentContentType?.lowercase()?.trim() else null,
                attachmentWidth = if (v.hasAttachment) dto.attachmentWidth else null,
                attachmentHeight = if (v.hasAttachment) dto.attachmentHeight else null,
                createdAt = now,
            )
        )

        // Capture the PREVIOUS message's sender/time before touchLastMessage overwrites them.
        if (responseTimeBooking != null) {
            recordChatResponseTime(responseTimeBooking, sender, thread.lastMessageSenderId, thread.lastMessageAt, now)
        }

        val previewText = if (v.hasAttachment) (v.trimmed.ifBlank { "📷 Фото" }) else v.trimmed
        thread.touchLastMessage(now, previewText, sender.id!!, "ALL")
        threadRepository.save(thread)

        outboxService.publish(
            DomainEvent.ChatMessageSent(
                aggregateId = message.id!!,
                data = ChatMessageEventData(
                    messageId = message.id!!,
                    threadId = thread.id!!,
                    bookingId = bookingId,
                    senderId = sender.id!!,
                    senderName = sender.name ?: "Пользователь",
                    senderRole = senderRole,
                    recipientId = recipientId,
                    recipientTelegramChatId = recipientTelegramChatId,
                    messagePreview = previewText.take(100),
                    serviceName = serviceName,
                    createdAt = now,
                ),
            )
        )

        return toDto(message, sender)
    }

    /**
     * Post a system card into a booking's thread (e.g. "new booking request"). Origin is the
     * system, so it bypasses the write policy + rate limit. Sender is set to the master (the
     * thread's owning side) to keep ChatMessage.sender non-null; messageType=SYSTEM and
     * [visibility] disambiguate it. Idempotent under outbox retry via [clientMessageId] (a
     * deterministic per-event id backed by the (thread_id, client_message_id) unique
     * constraint). It deliberately does NOT publish DomainEvent.ChatMessageSent — scoped cards
     * must stay silent so the client's inbox/push/Telegram fan-out never fires.
     */
    @Transactional
    fun postSystemMessage(
        booking: com.qleex.bookings.entity.Booking,
        text: String,
        visibility: ChatMessageVisibility,
        clientMessageId: UUID,
        systemAction: com.qleex.chat.enums.ChatSystemAction? = null,
    ): ChatMessage? {
        if (isPairBlocked(booking)) return null // don't post cards into a blocked pair
        val thread = getOrCreateThread(booking)

        messageRepository.findByThreadIdAndClientMessageId(thread.id!!, clientMessageId)?.let { return it }

        val now = Instant.now(clock)
        val saved = try {
            messageRepository.save(
                ChatMessage(
                    thread = thread,
                    sender = booking.master.user,
                    clientMessageId = clientMessageId,
                    messageType = ChatMessageType.SYSTEM,
                    visibility = visibility,
                    message = text,
                    systemAction = systemAction,
                    createdAt = now,
                )
            )
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            // Lost an idempotency race — the winning row is now visible.
            return messageRepository.findByThreadIdAndClientMessageId(thread.id!!, clientMessageId) ?: throw e
        }

        thread.touchLastMessage(now, text, booking.master.user.id!!, visibility.name)
        threadRepository.save(thread)
        return saved
    }

    /** Load the booking and post a system card in one transaction. Returns false if the booking is gone. */
    @Transactional
    fun postSystemMessageByBookingId(
        bookingId: UUID,
        text: String,
        visibility: ChatMessageVisibility,
        clientMessageId: UUID,
        systemAction: com.qleex.chat.enums.ChatSystemAction? = null,
    ): Boolean {
        val booking = bookingRepository.findById(bookingId).orElse(null) ?: return false
        return postSystemMessage(booking, text, visibility, clientMessageId, systemAction) != null
    }

    /**
     * Resolve a thread by its booking id (booking thread) OR its own id (relationship thread).
     * Booking-id is tried first so existing booking-keyed callers are byte-for-byte unchanged;
     * UUIDs are globally unique so there is no cross-table collision.
     */
    private fun resolveThreadByBookingOrThreadId(id: UUID): BookingChatThread =
        threadRepository.findByBookingId(id)
            ?: threadRepository.findById(id).orElseThrow { NotFoundException("Тема чата не найдена") }

    /** The other participant of this thread (for pair-level block). */
    private fun peerOf(user: User, thread: BookingChatThread): UUID {
        val (masterUserId, clientId) = thread.participants()
        return if (clientId == user.id) masterUserId else clientId
    }

    /** Block the OTHER participant (pair-level, applies across all threads). Booking- or thread-keyed. */
    @Transactional
    fun blockPeer(user: User, threadOrBookingId: UUID) {
        val thread = resolveThreadByBookingOrThreadId(threadOrBookingId)
        requireThreadParticipant(user, thread)
        chatBlockService?.block(user.id!!, peerOf(user, thread))
    }

    @Transactional
    fun unblockPeer(user: User, threadOrBookingId: UUID) {
        val thread = resolveThreadByBookingOrThreadId(threadOrBookingId)
        requireThreadParticipant(user, thread)
        chatBlockService?.unblock(user.id!!, peerOf(user, thread))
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
                    blocked = isPairBlocked(booking),
                ),
            )
        }

        val safeLimit = (limit ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
        val pageable = PageRequest.of(0, safeLimit)
        val isMaster = booking.master.user.id == user.id

        // Visibility-filtered at the query layer so a client never receives a MASTER_ONLY
        // system card, even across cursor pages (keyset pagination stays correct).
        val messages = if (afterMessageId != null) {
            // Scope the cursor lookup to THIS thread — a messageId from another thread must not
            // set the pagination position here.
            val cursorMsg = messageRepository.findById(afterMessageId).orElse(null)?.takeIf { it.thread.id == thread.id }
            if (cursorMsg != null) {
                messageRepository.findVisibleAfterCursor(thread.id!!, cursorMsg.createdAt, cursorMsg.id!!, isMaster, pageable)
            } else {
                messageRepository.findVisibleByThread(thread.id!!, isMaster, pageable)
            }
        } else {
            messageRepository.findVisibleByThread(thread.id!!, isMaster, pageable)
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
                peerLastReadAt = peerLastReadAt(thread, user),
                blocked = isPairBlocked(booking),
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
            peerLastReadAt = thread?.let { peerLastReadAt(it, user) },
            blocked = isPairBlocked(booking),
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
        upsertReadCursor(thread.id!!, user.id!!, now)

        // Live read-receipt: tell the peer (the author of the messages I just read) so their
        // ✓ flips to ✓✓ instantly. No-op when realtime is off (polling refreshes peerLastReadAt).
        val peerId = if (booking.client.id == user.id) booking.master.user.id else booking.client.id
        peerId?.let {
            realtimePublisher?.sendReadReceipt(it, com.qleex.chat.ws.ReadReceiptWsDto(bookingId = bookingId, readerId = user.id!!, lastReadAt = now))
        }

        return MarkReadResultDto(count = 0)
    }

    /**
     * Upsert the (thread, user) read cursor to `now`. F31: two devices both miss the row and both
     * save → the second hits the composite PK; re-read the winner and bump its lastReadAt if newer.
     */
    private fun upsertReadCursor(threadId: UUID, userId: UUID, now: Instant) {
        val existing = cursorRepository.findByThreadIdAndUserId(threadId, userId)
        if (existing != null) {
            existing.lastReadAt = now
            existing.updatedAt = now
            cursorRepository.save(existing)
        } else {
            try {
                cursorRepository.save(ChatReadCursor(threadId = threadId, userId = userId, lastReadAt = now, updatedAt = now))
            } catch (_: org.springframework.dao.DataIntegrityViolationException) {
                val winner = cursorRepository.findByThreadIdAndUserId(threadId, userId)
                if (winner != null && winner.lastReadAt.isBefore(now)) {
                    winner.lastReadAt = now
                    winner.updatedAt = now
                    cursorRepository.save(winner)
                }
            }
        }
    }

    // ── Pair-chat: bookingless relationship threads (master⇄client direct) ──────────────

    /**
     * Resolve or create the (master, client) relationship thread. Idempotent vs ux_bct_relationship.
     * Returns (thread, created) — `created` is true ONLY on the row this call actually inserted, so a
     * TOCTOU loser that catch-rereads the winner's row reports false (no duplicate initiate-audit).
     */
    private fun getOrCreateRelationshipThread(masterUser: User, client: User): Pair<BookingChatThread, Boolean> {
        threadRepository.findByMasterUserIdAndClientIdAndBookingIsNull(masterUser.id!!, client.id!!)?.let { return it to false }
        val now = Instant.now(clock)
        return try {
            threadRepository.save(BookingChatThread(masterUser = masterUser, client = client, openedAt = now, createdAt = now)) to true
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            (threadRepository.findByMasterUserIdAndClientIdAndBookingIsNull(masterUser.id!!, client.id!!) ?: throw e) to false
        }
    }

    /** Per-master cap on distinct-client conversations OPENED per day (anti-spam / 38-ФЗ). */
    private fun checkInitiateRateLimit(masterUserId: UUID) {
        // Callers gate on the flag before reaching here; a null flag at this point is a wiring bug, not a benign skip.
        val flag = checkNotNull(pairChatFlag) { "pairChatFlag required for initiate rate limit" }
        val key = "chat:initiate:$masterUserId"
        try {
            val count = redisTemplate.opsForValue().increment(key) ?: 1
            if (count == 1L) redisTemplate.expire(key, java.time.Duration.ofDays(1))
            if (count > flag.props.maxInitiationsPerDay) {
                meterRegistry?.counter("pair_chat.initiate", "result", "rate_limited")?.increment()
                throw BusinessRuleException("Слишком много новых диалогов за сегодня", ErrorCode.RATE_LIMITED)
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (e: Exception) {
            log.warn("Redis initiate rate limit check failed, allowing: {}", e.message)
        }
    }

    /** MASTER opens (or continues) a direct chat with an existing client. Flag + prior-relationship gated. */
    @Transactional
    fun sendDirectMessage(master: User, clientId: UUID, dto: SendChatMessageDto): OpenDirectChatResultDto {
        (pairChatFlag ?: throw BusinessRuleException("Раздел недоступен")).requireEnabled()
        val policy = relationshipChatPolicy ?: throw BusinessRuleException("Раздел недоступен")
        val masterProfile = masterProfileRepository?.findByUserId(master.id!!) ?: throw NotFoundException("Профиль мастера не найден")
        if (!policy.canInitiate(master.id!!, masterProfile.id!!, clientId)) {
            meterRegistry?.counter("pair_chat.initiate", "result", "denied")?.increment()
            throw AccessDeniedException("Чат с этим клиентом недоступен")
        }
        val v = validateMessageContent(master, dto) // validate before opening a thread
        val client = userRepository?.findById(clientId)?.orElse(null) ?: throw NotFoundException("Клиент не найден")

        val existing = threadRepository.findByMasterUserIdAndClientIdAndBookingIsNull(master.id!!, clientId)
        val thread = if (existing != null) {
            meterRegistry?.counter("pair_chat.initiate", "result", "reused")?.increment()
            existing
        } else {
            val (t, created) = getOrCreateRelationshipThread(master, client)
            if (created) {
                // Charge the per-master daily cap only on the row WE actually inserted — a TOCTOU loser
                // that catch-rereads the winner's thread reports created=false and must not be charged
                // (else two concurrent first-messages burn two slots for one conversation). Over-cap
                // throws here, after the save; the @Transactional rolls the orphan thread back.
                checkInitiateRateLimit(master.id!!)
                meterRegistry?.counter("pair_chat.initiate", "result", "created")?.increment()
                // Cross-account-safety + 38-ФЗ trail: audit each real initiate once (no message body).
                auditService?.log(
                    "CHAT_PAIR_INITIATED", master.id, "CHAT_THREAD", t.id.toString(),
                    """{"masterProfileId":"${masterProfile.id}","clientId":"$clientId"}""",
                )
            } else {
                meterRegistry?.counter("pair_chat.initiate", "result", "reused")?.increment()
            }
            t
        }
        val now = Instant.now(clock)
        val message = sendIntoThread(
            thread, master, dto, v, now,
            recipientId = clientId, recipientTelegramChatId = client.telegramClientChatId,
            senderRole = "MASTER", bookingId = null, serviceName = null, responseTimeBooking = null,
        )
        return OpenDirectChatResultDto(threadId = thread.id!!, message = message)
    }

    /** Reply into an EXISTING thread by threadId (relationship OR booking). Block re-checked on every send. */
    @Transactional
    fun sendMessageByThread(user: User, threadId: UUID, dto: SendChatMessageDto): ChatMessageDto {
        val thread = threadRepository.findById(threadId).orElseThrow { NotFoundException("Тема чата не найдена") }
        requireThreadParticipant(user, thread)
        val now = Instant.now(clock)
        val (masterUserId, clientId) = thread.participants()
        if (isPairBlocked(masterUserId, clientId)) throw BusinessRuleException("Сообщения в этом чате заблокированы")

        val booking = thread.booking
        if (booking != null) {
            if (!chatPolicy.canWrite(user, booking, now)) throw AccessDeniedException("Чат недоступен для этой записи")
        } else {
            (pairChatFlag ?: throw BusinessRuleException("Раздел недоступен")).requireEnabled()
        }
        val v = validateMessageContent(user, dto)
        val recipientIsClient = user.id == masterUserId
        val recipientUser: User = if (recipientIsClient) (booking?.client ?: thread.client!!) else (booking?.master?.user ?: thread.masterUser!!)
        val recipientTgChatId = if (recipientIsClient) recipientUser.telegramClientChatId
            else (recipientUser.telegramClientChatId ?: recipientUser.telegramMasterChatId)
        return sendIntoThread(
            thread, user, dto, v, now,
            recipientId = recipientUser.id!!, recipientTelegramChatId = recipientTgChatId,
            senderRole = if (clientId == user.id) "CLIENT" else "MASTER",
            bookingId = booking?.id, serviceName = booking?.service?.name, responseTimeBooking = booking,
        )
    }

    /** Messages by threadId (relationship OR booking). */
    @Transactional(readOnly = true)
    fun getMessagesByThread(user: User, threadId: UUID, afterMessageId: UUID?, limit: Int?): ChatMessagesResponseDto {
        val thread = threadRepository.findById(threadId).orElseThrow { NotFoundException("Тема чата не найдена") }
        requireThreadParticipant(user, thread)
        val booking = thread.booking
        if (booking == null) (pairChatFlag ?: throw BusinessRuleException("Раздел недоступен")).requireEnabled()
        val (masterUserId, _) = thread.participants()
        val isMaster = masterUserId == user.id
        val safeLimit = (limit ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
        val pageable = PageRequest.of(0, safeLimit)
        val messages = if (afterMessageId != null) {
            val cursorMsg = messageRepository.findById(afterMessageId).orElse(null)?.takeIf { it.thread.id == thread.id }
            if (cursorMsg != null) messageRepository.findVisibleAfterCursor(thread.id!!, cursorMsg.createdAt, cursorMsg.id!!, isMaster, pageable)
            else messageRepository.findVisibleByThread(thread.id!!, isMaster, pageable)
        } else {
            messageRepository.findVisibleByThread(thread.id!!, isMaster, pageable)
        }
        return ChatMessagesResponseDto(
            messages = messages.map { toDto(it, user) },
            threadInfo = buildThreadInfo(user, thread),
        )
    }

    /** Thread metadata (writability/unread/block/read-receipt) for either thread kind. */
    private fun buildThreadInfo(user: User, thread: BookingChatThread): ChatThreadInfoDto {
        val (masterUserId, clientId) = thread.participants()
        val booking = thread.booking
        val now = Instant.now(clock)
        return ChatThreadInfoDto(
            threadId = thread.id!!,
            bookingId = booking?.id,
            chatAvailable = booking?.let { chatPolicy.isChatAvailable(it, now) } ?: true,
            chatWritable = booking?.let { chatPolicy.canWrite(user, it, now) } ?: !isPairBlocked(masterUserId, clientId),
            chatWritableUntil = booking?.let { chatPolicy.chatWritableUntil(it) },
            chatClosed = thread.status == ChatThreadStatus.CLOSED,
            unreadCount = getUnreadCountForThread(thread.id!!, user.id!!),
            peerLastReadAt = peerLastReadAt(thread, user),
            blocked = isPairBlocked(masterUserId, clientId),
        )
    }

    /** Thread metadata by threadId (relationship OR booking; both participants). */
    @Transactional(readOnly = true)
    fun getThreadInfoByThread(user: User, threadId: UUID): ChatThreadInfoDto {
        val thread = threadRepository.findById(threadId).orElseThrow { NotFoundException("Тема чата не найдена") }
        requireThreadParticipant(user, thread)
        if (thread.booking == null) (pairChatFlag ?: throw BusinessRuleException("Раздел недоступен")).requireEnabled()
        return buildThreadInfo(user, thread)
    }

    @Transactional
    fun markReadByThread(user: User, threadId: UUID): MarkReadResultDto {
        val thread = threadRepository.findById(threadId).orElseThrow { NotFoundException("Тема чата не найдена") }
        requireThreadParticipant(user, thread)
        // Kill-switch parity with get/send: when off, relationship read-receipts must not fire either.
        if (thread.booking == null) (pairChatFlag ?: throw BusinessRuleException("Раздел недоступен")).requireEnabled()
        val now = Instant.now(clock)
        upsertReadCursor(thread.id!!, user.id!!, now)
        val (masterUserId, clientId) = thread.participants()
        val peerId = if (clientId == user.id) masterUserId else clientId
        realtimePublisher?.sendReadReceipt(
            peerId,
            com.qleex.chat.ws.ReadReceiptWsDto(bookingId = thread.booking?.id ?: thread.id!!, readerId = user.id!!, lastReadAt = now),
        )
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

    /**
     * Unified inbox: page through every thread the user participates in (as client OR master),
     * newest activity first. Conversations are per-booking and never merged by peer — two
     * bookings with the same master are two distinct rows. Unread is batched; the row is
     * labelled with peer + service + status so same-peer bookings are unmistakable.
     */
    @Transactional(readOnly = true)
    fun listInbox(user: User, page: Int, size: Int, q: String? = null, filter: String? = null): ChatInboxPageDto {
        val safeSize = size.coerceIn(1, MAX_PAGE_SIZE)
        val safePage = page.coerceAtLeast(0)
        // Per-user chat volume is booking-scoped (low); fetch a bounded set and apply
        // search / filter / pref-sort in-service so pagination stays correct across them.
        val threads = threadRepository.findThreadsForUser(user.id!!, PageRequest.of(0, INBOX_FETCH_CAP))
        if (threads.size >= INBOX_FETCH_CAP) {
            // Hit the bounded fetch — older conversations are silently dropped from the inbox.
            // Surfaced (not raised) so ops can see when a real user exceeds the cap.
            log.warn("Chat inbox fetch hit the {}-thread cap for user {} — older threads truncated", INBOX_FETCH_CAP, user.id)
            meterRegistry?.counter("chat.inbox.truncated")?.increment()
        }
        val prefs = prefRepository.findAllByUserId(user.id!!).associateBy { it.threadId }
        // Thread-keyed (booking-agnostic) so relationship threads count too.
        val unreadMap = getUnreadCountForThreads(user.id!!, threads.map { it.id!! })
        val blockedPeers = chatBlockService?.blockedPeerIds(user.id!!) ?: emptySet()
        val now = Instant.now(clock)
        val query = q?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val wantArchived = filter == "archived"
        val wantUnread = filter == "unread"

        val built = threads.mapNotNull { thread ->
            // Participants-based peer resolution — booking-scoped OR relationship thread.
            val (masterUserId, _) = thread.participants()
            val viewerIsMaster = masterUserId == user.id
            val booking = thread.booking
            val peer = booking?.let { if (viewerIsMaster) it.client else it.master.user }
                ?: if (viewerIsMaster) thread.client!! else thread.masterUser!!

            // Resolve the preview the viewer is allowed to see (MASTER_ONLY/CLIENT_ONLY fallback;
            // hide the row when nothing is visible to this viewer).
            // Cheap filters first (pref + unread are already in memory) — avoids the fallback
            // query below for rows that will be dropped anyway.
            val pref = prefs[thread.id!!]
            val archived = pref?.archivedAt != null
            if (wantArchived != archived) return@mapNotNull null // default view hides archived; archive view shows only archived
            val unread = unreadMap[thread.id!!] ?: 0
            if (wantUnread && unread == 0) return@mapNotNull null

            val denormVisible = when (thread.lastMessageVisibility) {
                null, ChatMessageVisibility.ALL.name -> true
                ChatMessageVisibility.MASTER_ONLY.name -> viewerIsMaster
                ChatMessageVisibility.CLIENT_ONLY.name -> !viewerIsMaster
                else -> true
            }
            val preview: String?
            val previewAt: Instant?
            val previewIsMine: Boolean
            if (denormVisible) {
                preview = thread.lastMessagePreview
                previewAt = thread.lastMessageAt
                previewIsMine = thread.lastMessageSenderId == user.id
            } else {
                val latest = messageRepository
                    .findLatestVisibleForViewer(thread.id!!, viewerIsMaster, PageRequest.of(0, 1))
                    .firstOrNull()
                    ?: return@mapNotNull null
                preview = latest.message.take(100)
                previewAt = latest.createdAt
                previewIsMine = latest.messageType != ChatMessageType.SYSTEM && latest.sender.id == user.id
            }

            if (query != null) {
                val hay = listOfNotNull(peer.name, booking?.service?.name, preview).joinToString(" ").lowercase()
                if (!hay.contains(query)) return@mapNotNull null
            }

            val row = ChatInboxRowDto(
                threadId = thread.id!!,
                bookingId = booking?.id,
                peerId = peer.id!!,
                peerName = peer.name,
                peerAvatarUrl = peer.avatarUrl,
                serviceName = booking?.service?.name,
                bookingStatus = booking?.status?.name,
                startsAt = booking?.startsAt,
                lastMessagePreview = preview,
                lastMessageAt = previewAt,
                lastMessageIsMine = previewIsMine,
                unreadCount = unread,
                // Relationship-thread writability is decided in Phase 2; booking threads unchanged.
                chatWritable = booking?.let { chatPolicy.canWrite(user, it, now) } ?: true,
                muted = pref?.muted == true,
                pinned = pref?.pinnedAt != null,
                blocked = peer.id in blockedPeers,
            )
            pref to row
        }

        // Pinned first (most-recently pinned on top), then by last activity.
        val sorted = built.sortedWith(
            compareByDescending<Pair<com.qleex.chat.entity.ChatThreadPref?, ChatInboxRowDto>> { it.first?.pinnedAt != null }
                .thenByDescending { it.first?.pinnedAt ?: Instant.EPOCH }
                .thenByDescending { it.second.lastMessageAt ?: Instant.EPOCH },
        ).map { it.second }

        val from = safePage * safeSize
        val pageRows = if (from >= sorted.size) emptyList() else sorted.subList(from, minOf(from + safeSize, sorted.size))
        return ChatInboxPageDto(rows = pageRows, hasMore = from + safeSize < sorted.size)
    }

    /** Toggle a per-thread inbox preference (mute / pin / archive). Returns the resulting flags. */
    @Transactional
    fun toggleThreadPref(user: User, threadOrBookingId: UUID, action: String): Map<String, Boolean> {
        val thread = resolveThreadByBookingOrThreadId(threadOrBookingId)
        requireThreadParticipant(user, thread)
        if (action != "mute" && action != "pin" && action != "archive") {
            throw BusinessRuleException("Неизвестное действие")
        }
        val now = Instant.now(clock)
        val pref = prefRepository.findByThreadIdAndUserId(thread.id!!, user.id!!)
            ?: try {
                prefRepository.save(com.qleex.chat.entity.ChatThreadPref(threadId = thread.id!!, userId = user.id!!))
            } catch (_: org.springframework.dao.DataIntegrityViolationException) {
                // Concurrent first-toggle from another tab won the PK race — re-read the winner.
                prefRepository.findByThreadIdAndUserId(thread.id!!, user.id!!)
                    ?: throw IllegalStateException("pref row vanished after constraint")
            }
        when (action) {
            "mute" -> pref.muted = !pref.muted
            "pin" -> pref.pinnedAt = if (pref.pinnedAt == null) now else null
            "archive" -> pref.archivedAt = if (pref.archivedAt == null) now else null
        }
        pref.updatedAt = now
        prefRepository.save(pref)
        return mapOf("muted" to pref.muted, "pinned" to (pref.pinnedAt != null), "archived" to (pref.archivedAt != null))
    }

    /** Aggregate unread across all the user's threads — for the nav badge. */
    @Transactional(readOnly = true)
    fun getUnreadTotal(user: User): ChatUnreadTotalDto =
        ChatUnreadTotalDto(count = messageRepository.countUnreadTotalForUser(user.id!!, Instant.EPOCH))

    fun getUnreadCountForBookings(userId: UUID, bookingIds: List<UUID>): Map<UUID, Int> {
        if (bookingIds.isEmpty()) return emptyMap()
        val threads = threadRepository.findAllByBookingIdIn(bookingIds)
        if (threads.isEmpty()) return emptyMap()

        // findAllByBookingIdIn returns only booking-scoped threads → booking is non-null here.
        val threadIdToBookingId = threads.mapNotNull { t -> t.booking?.id?.let { t.id!! to it } }.toMap()
        // Single grouped query (cursors handled in-SQL) — no per-thread N+1.
        val rows = messageRepository.countUnreadPerThread(threads.map { it.id!! }, userId, Instant.EPOCH)
        val result = mutableMapOf<UUID, Int>()
        for (row in rows) {
            val threadId = row[0] as UUID
            val count = (row[1] as Long).toInt()
            if (count > 0) threadIdToBookingId[threadId]?.let { result[it] = count }
        }
        return result
    }

    /** Unread per threadId (booking-agnostic) — for the inbox, which mixes booking + relationship threads. */
    private fun getUnreadCountForThreads(userId: UUID, threadIds: List<UUID>): Map<UUID, Int> {
        if (threadIds.isEmpty()) return emptyMap()
        val rows = messageRepository.countUnreadPerThread(threadIds, userId, Instant.EPOCH)
        val result = mutableMapOf<UUID, Int>()
        for (row in rows) {
            val count = (row[1] as Long).toInt()
            if (count > 0) result[row[0] as UUID] = count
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

    /** Report a message in a relationship (pair-chat) thread → SAFETY ticket linked to the thread. */
    @Transactional
    fun reportMessageByThread(user: User, threadId: UUID, messageId: UUID) {
        val thread = threadRepository.findById(threadId).orElseThrow { NotFoundException("Тема чата не найдена") }
        requireThreadParticipant(user, thread)
        if (thread.booking == null) (pairChatFlag ?: throw BusinessRuleException("Раздел недоступен")).requireEnabled()
        val message = messageRepository.findById(messageId).orElseThrow { NotFoundException("Сообщение не найдено") }
        if (message.thread.id != thread.id) throw NotFoundException("Сообщение не найдено")
        if (message.sender.id == user.id) throw BusinessRuleException("Нельзя пожаловаться на своё сообщение")
        meterRegistry?.counter("pair_chat.report")?.increment()
        supportTicketService.createTicket(
            user,
            CreateTicketDto(
                type = TicketType.COMPLAINT,
                threadId = threadId,
                message = buildRelationshipReportSnapshot(message),
                category = TicketCategory.SAFETY,
                source = TicketSource.PROFILE,
            ),
        )
    }

    private fun buildRelationshipReportSnapshot(message: ChatMessage): String = """[Жалоба на сообщение в личном чате]
Тема: ${message.thread.id}
Отправитель: ${message.sender.name ?: "ID ${message.sender.id}"}
Сообщение: "${message.message}"
Отправлено: ${message.createdAt}"""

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

    private fun isPairBlocked(booking: com.qleex.bookings.entity.Booking): Boolean {
        val clientId = booking.client.id ?: return false
        val masterUserId = booking.master.user.id ?: return false
        return isPairBlocked(masterUserId, clientId)
    }

    /** Participants-based block check — works for booking-scoped and relationship threads alike. */
    private fun isPairBlocked(masterUserId: UUID, clientId: UUID): Boolean {
        val svc = chatBlockService ?: return false
        return svc.isBlockedBetween(clientId, masterUserId)
    }

    /** Authorization for a thread-addressed path (booking-scoped or relationship) — participant-only. */
    private fun requireThreadParticipant(user: User, thread: BookingChatThread) {
        val (masterUserId, clientId) = thread.participants()
        if (user.id != masterUserId && user.id != clientId) {
            throw AccessDeniedException("Чат недоступен")
        }
    }

    /** The other participant's last-read timestamp — drives the sender's read receipt. */
    private fun peerLastReadAt(thread: BookingChatThread, viewer: User): Instant? {
        val (masterUserId, clientId) = thread.participants()
        val peerId = if (clientId == viewer.id) masterUserId else clientId
        return cursorRepository.findByThreadIdAndUserId(thread.id!!, peerId)?.lastReadAt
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
        val (_, threadClientId) = message.thread.participants()
        val senderRole = when {
            message.messageType == ChatMessageType.SYSTEM -> "SYSTEM"
            threadClientId == message.sender.id -> "CLIENT"
            else -> "MASTER"
        }
        return ChatMessageDto(
            id = message.id!!,
            senderId = message.sender.id!!,
            senderName = message.sender.name,
            senderRole = senderRole,
            isMe = message.messageType != ChatMessageType.SYSTEM && message.sender.id == viewer.id,
            message = message.message,
            messageType = message.messageType.name,
            visibility = message.visibility.name,
            systemAction = message.systemAction?.name,
            clientMessageId = message.clientMessageId,
            attachmentUrl = message.attachmentObjectKey?.let { storageService.getPublicUrl(it) },
            attachmentWidth = message.attachmentWidth,
            attachmentHeight = message.attachmentHeight,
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
