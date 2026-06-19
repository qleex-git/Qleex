package com.qleex.chat

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.entity.ChatMessage
import com.qleex.chat.enums.ChatMessageType
import com.qleex.chat.enums.ChatMessageVisibility
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.chat.repository.ChatReadCursorRepository
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.support.SupportTicketService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.domain.Pageable
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ChatServiceSystemMessageTest {

    @Mock lateinit var threadRepository: BookingChatThreadRepository
    @Mock lateinit var messageRepository: ChatMessageRepository
    @Mock lateinit var cursorRepository: ChatReadCursorRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var supportTicketService: SupportTicketService
    @Mock lateinit var redisTemplate: StringRedisTemplate
    @Mock lateinit var storageService: com.qleex.storage.StorageService
    @Mock lateinit var prefRepository: com.qleex.chat.entity.ChatThreadPrefRepository

    private lateinit var chatService: ChatService
    private val chatPolicy = BookingChatPolicy()
    private val clock = Clock.fixed(Instant.parse("2025-06-01T08:00:00Z"), ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val threadId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Client")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, name = "Master")

    private fun setId(e: Any, id: UUID) {
        val f = e.javaClass.getDeclaredField("id"); f.isAccessible = true; f.set(e, id)
    }

    private fun booking(status: BookingStatus = BookingStatus.PENDING): Booking {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also { setId(it, UUID.randomUUID()) }
        val svc = MasterService(master = profile, name = "Haircut", priceKopecks = 200000, durationMinutes = 60).also { setId(it, UUID.randomUUID()) }
        return Booking(
            client = clientUser, master = profile, service = svc,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"), endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status, servicePriceSnapshotKopecks = svc.priceKopecks, depositPercentSnapshot = 20,
        ).also { setId(it, bookingId) }
    }

    private fun thread(b: Booking) = BookingChatThread(booking = b).also { setId(it, threadId) }

    @BeforeEach
    fun setUp() {
        chatService = ChatService(
            threadRepository, messageRepository, cursorRepository, bookingRepository,
            chatPolicy, outboxService, supportTicketService, redisTemplate, storageService, prefRepository, clock,
        )
    }

    @Test
    fun `postSystemMessage saves a MASTER_ONLY SYSTEM message and stays silent`() {
        val b = booking()
        val t = thread(b)
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(t)
        whenever(messageRepository.findByThreadIdAndClientMessageId(eq(threadId), any())).thenReturn(null)
        whenever(messageRepository.save(any<ChatMessage>())).thenAnswer { it.arguments[0] as ChatMessage }

        val cmid = UUID.randomUUID()
        chatService.postSystemMessage(b, "Новая заявка", ChatMessageVisibility.MASTER_ONLY, cmid)

        verify(messageRepository).save(argThat<ChatMessage> {
            this.messageType == ChatMessageType.SYSTEM &&
                this.visibility == ChatMessageVisibility.MASTER_ONLY &&
                this.sender.id == masterUserId &&
                this.message == "Новая заявка"
        })
        // Critical: scoped system cards must NOT fan out via the chat-message event.
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `postSystemMessage is idempotent on duplicate clientMessageId`() {
        val b = booking()
        val t = thread(b)
        val existing = ChatMessage(thread = t, sender = masterUser, messageType = ChatMessageType.SYSTEM,
            visibility = ChatMessageVisibility.MASTER_ONLY, message = "Новая заявка").also { setId(it, UUID.randomUUID()) }
        val cmid = UUID.randomUUID()
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(t)
        whenever(messageRepository.findByThreadIdAndClientMessageId(threadId, cmid)).thenReturn(existing)

        chatService.postSystemMessage(b, "Новая заявка", ChatMessageVisibility.MASTER_ONLY, cmid)

        verify(messageRepository, never()).save(any<ChatMessage>())
    }

    @Test
    fun `getMessages filters by viewer — client passes isMaster=false`() {
        val b = booking(BookingStatus.CONFIRMED)
        val t = thread(b)
        whenever(bookingRepository.findById(bookingId)).thenReturn(java.util.Optional.of(b))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(t)
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, clientId)).thenReturn(null)
        whenever(messageRepository.countUnreadAfterCursor(any(), any(), any())).thenReturn(0)
        whenever(messageRepository.findVisibleByThread(eq(threadId), eq(false), any<Pageable>())).thenReturn(emptyList())

        chatService.getMessages(clientUser, bookingId, null, null)

        // The client must be queried with isMaster=false so MASTER_ONLY rows are excluded at the DB.
        verify(messageRepository).findVisibleByThread(eq(threadId), eq(false), any())
    }

    @Test
    fun `getMessages passes isMaster=true for the master viewer`() {
        val b = booking(BookingStatus.CONFIRMED)
        val t = thread(b)
        whenever(bookingRepository.findById(bookingId)).thenReturn(java.util.Optional.of(b))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(t)
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, masterUserId)).thenReturn(null)
        whenever(messageRepository.countUnreadAfterCursor(any(), any(), any())).thenReturn(0)
        whenever(messageRepository.findVisibleByThread(eq(threadId), eq(true), any<Pageable>())).thenReturn(emptyList())

        chatService.getMessages(masterUser, bookingId, null, null)

        verify(messageRepository).findVisibleByThread(eq(threadId), eq(true), any())
    }
}
