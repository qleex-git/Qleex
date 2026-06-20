package com.qleex.chat

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.dto.SendChatMessageDto
import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.entity.ChatMessage
import com.qleex.chat.entity.ChatReadCursor
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.chat.repository.ChatReadCursorRepository
import com.qleex.common.exception.BusinessRuleException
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
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageRequest
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.security.access.AccessDeniedException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class ChatServiceTest {

    @Mock lateinit var threadRepository: BookingChatThreadRepository

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var cursorRepository: ChatReadCursorRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var supportTicketService: SupportTicketService

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var storageService: com.qleex.storage.StorageService

    @Mock lateinit var prefRepository: com.qleex.chat.entity.ChatThreadPrefRepository

    @Mock lateinit var masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository

    @Mock lateinit var chatBlockService: com.qleex.chat.block.ChatBlockService

    @Mock lateinit var valueOps: ValueOperations<String, String>

    private lateinit var chatService: ChatService
    private val chatPolicy = BookingChatPolicy()

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val threadId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val messageId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Client Name")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, name = "Master Name")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testBooking(
        status: BookingStatus = BookingStatus.CONFIRMED,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
        completedAt: Instant? = null,
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        booking.completedAt = completedAt
        setId(booking, bookingId)
        return booking
    }

    private fun testThread(booking: Booking): BookingChatThread {
        val thread = BookingChatThread(booking = booking)
        setId(thread, threadId)
        return thread
    }

    private fun testMessage(thread: BookingChatThread, sender: com.qleex.users.entity.User, msg: String = "Hello"): ChatMessage {
        val message = ChatMessage(thread = thread, sender = sender, message = msg, createdAt = fixedInstant)
        setId(message, messageId)
        return message
    }

    @BeforeEach
    fun setUp() {
        lenient().whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        lenient().whenever(valueOps.increment(any<String>())).thenReturn(1L)

        chatService = ChatService(
            threadRepository,
            messageRepository,
            cursorRepository,
            bookingRepository,
            chatPolicy,
            outboxService,
            supportTicketService,
            redisTemplate,
            storageService,
            prefRepository,
            fixedClock,
            masterProfileRepository = masterProfileRepository,
            chatBlockService = chatBlockService,
        )
    }

    // --- admin read ---

    @Test
    fun `getMessagesForAdmin returns empty when no thread`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(null)

        assertTrue(chatService.getMessagesForAdmin(bookingId).isEmpty())
    }

    @Test
    fun `getMessagesForAdmin maps sender role without participant check`() {
        val booking = testBooking()
        val thread = testThread(booking)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findByThreadIdWithSender(any(), any()))
            .thenReturn(
                listOf(
                    testMessage(thread, clientUser, "from client").also { setId(it, UUID.fromString("00000000-0000-0000-0000-0000000000a1")) },
                    testMessage(thread, masterUser, "from master").also { setId(it, UUID.fromString("00000000-0000-0000-0000-0000000000a2")) },
                ),
            )

        val result = chatService.getMessagesForAdmin(bookingId)

        assertEquals(2, result.size)
        assertEquals("CLIENT", result[0].senderRole)
        assertEquals("from client", result[0].message)
        assertEquals("MASTER", result[1].senderRole)
    }

    // --- sendMessage tests ---

    @Test
    fun `sendMessage creates message for CONFIRMED booking`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val message = testMessage(thread, clientUser, "Hello")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(message)

        val result = chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello"))

        assertEquals(messageId, result.id)
        assertEquals("Hello", result.message)
        assertEquals("CLIENT", result.senderRole)
        assertTrue(result.isMe)
        verify(outboxService).publish(any())
    }

    @Test
    fun `sendMessage works for CLIENT_ARRIVED booking`() {
        val booking = testBooking(status = BookingStatus.CLIENT_ARRIVED)
        val thread = testThread(booking)
        val message = testMessage(thread, clientUser)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(message)

        val result = chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "On my way"))
        assertNotNull(result)
    }

    @Test
    fun `sendMessage works for COMPLETED within 24h`() {
        val completedAt = fixedInstant.minusSeconds(3600) // 1h ago
        val booking = testBooking(status = BookingStatus.COMPLETED, completedAt = completedAt)
        val thread = testThread(booking)
        val message = testMessage(thread, clientUser)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(message)

        val result = chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Thanks!"))
        assertNotNull(result)
    }

    @Test
    fun `sendMessage fails for COMPLETED over 24h`() {
        val completedAt = fixedInstant.minusSeconds(25 * 3600) // 25h ago
        val booking = testBooking(status = BookingStatus.COMPLETED, completedAt = completedAt)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello"))
        }
    }

    @Test
    fun `sendMessage fails for PENDING booking`() {
        val booking = testBooking(status = BookingStatus.PENDING)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello"))
        }
    }

    @Test
    fun `sendMessage fails for CANCELLED booking`() {
        val booking = testBooking(status = BookingStatus.CANCELLED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello"))
        }
    }

    @Test
    fun `sendMessage fails for non-participant`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val outsider = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            chatService.sendMessage(outsider, bookingId, SendChatMessageDto(message = "Hello"))
        }
    }

    @Test
    fun `sendMessage returns existing for duplicate clientMessageId`() {
        val clientMsgId = UUID.randomUUID()
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val existingMessage = testMessage(thread, clientUser, "Hello")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findByThreadIdAndClientMessageId(threadId, clientMsgId)).thenReturn(existingMessage)

        val result = chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello", clientMessageId = clientMsgId))

        assertEquals(messageId, result.id)
        verify(messageRepository, never()).save(any<ChatMessage>())
    }

    @Test
    fun `sendMessage duplicate clientMessageId does not create second row`() {
        val clientMsgId = UUID.randomUUID()
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val existingMessage = testMessage(thread, clientUser, "Hello")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findByThreadIdAndClientMessageId(threadId, clientMsgId)).thenReturn(existingMessage)

        chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello", clientMessageId = clientMsgId))
        verify(messageRepository, never()).save(any<ChatMessage>())
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `sendMessage rejected when the client-master pair is blocked (pair-level, any booking)`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(chatBlockService.isBlockedBetween(clientId, masterUserId)).thenReturn(true)

        val ex = assertThrows(BusinessRuleException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Привет"))
        }
        assertTrue(ex.message!!.contains("заблокированы"))
        verify(messageRepository, never()).save(any<ChatMessage>())
    }

    @Test
    fun `sendMessage rate limit exceeded returns 429`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(valueOps.increment(any<String>())).thenReturn(31L)

        val ex = assertThrows(BusinessRuleException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "Hello"))
        }
        assertTrue(ex.message!!.contains("Слишком много сообщений"))
    }

    @Test
    fun `sendMessage records master chat response latency when replying to a client`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking).also {
            it.lastMessageSenderId = clientId           // previous message was from the client
            it.lastMessageAt = fixedInstant.minusSeconds(600) // 10 minutes ago
        }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(testMessage(thread, masterUser, "уже бегу"))

        chatService.sendMessage(masterUser, bookingId, SendChatMessageDto(message = "уже бегу"))

        verify(masterProfileRepository).updateChatResponseStats(eq(masterId), eq(10.0), eq(1))
    }

    @Test
    fun `sendMessage does NOT record response time when the master replies to own message`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking).also {
            it.lastMessageSenderId = masterUserId       // previous was the master's own message
            it.lastMessageAt = fixedInstant.minusSeconds(600)
        }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(testMessage(thread, masterUser))

        chatService.sendMessage(masterUser, bookingId, SendChatMessageDto(message = "ещё"))

        verify(masterProfileRepository, never()).updateChatResponseStats(any(), any(), any())
    }

    @Test
    fun `sendMessage does NOT record response time for replies older than the 24h cap`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking).also {
            it.lastMessageSenderId = clientId
            it.lastMessageAt = fixedInstant.minusSeconds(25 * 3600) // 25h ago → over cap
        }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(testMessage(thread, masterUser))

        chatService.sendMessage(masterUser, bookingId, SendChatMessageDto(message = "извините за задержку"))

        verify(masterProfileRepository, never()).updateChatResponseStats(any(), any(), any())
    }

    @Test
    fun `sendMessage with a chat-scoped attachment creates an IMAGE message`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val saved = ChatMessage(thread = thread, sender = clientUser, messageType = com.qleex.chat.enums.ChatMessageType.IMAGE,
            message = "", attachmentObjectKey = "chat/original/$clientId/x.jpg", attachmentContentType = "image/jpeg").also { setId(it, messageId) }

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.save(any<ChatMessage>())).thenReturn(saved)
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn/x.jpg")

        val result = chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(
            message = "", attachmentObjectKey = "chat/original/$clientId/x.jpg", attachmentContentType = "image/jpeg",
        ))

        assertEquals("IMAGE", result.messageType)
        assertEquals("https://cdn/x.jpg", result.attachmentUrl)
        verify(messageRepository).save(argThat<ChatMessage> {
            this.messageType == com.qleex.chat.enums.ChatMessageType.IMAGE &&
                this.attachmentObjectKey == "chat/original/$clientId/x.jpg"
        })
    }

    @Test
    fun `sendMessage rejects an attachment key not owned by the sender`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(
                attachmentObjectKey = "chat/original/${UUID.randomUUID()}/x.jpg", attachmentContentType = "image/jpeg",
            ))
        }
    }

    @Test
    fun `sendMessage blank message fails`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "   "))
        }
    }

    @Test
    fun `sendMessage too long message fails`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            chatService.sendMessage(clientUser, bookingId, SendChatMessageDto(message = "a".repeat(1001)))
        }
    }

    // --- getMessages tests ---

    @Test
    fun `getMessages returns full list ordered`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val msg1 = testMessage(thread, clientUser, "Hello").also { setId(it, UUID.fromString("00000000-0000-0000-0000-000000000061")) }
        val msg2 = testMessage(thread, masterUser, "Hi").also { setId(it, UUID.fromString("00000000-0000-0000-0000-000000000062")) }

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findVisibleByThread(eq(threadId), any(), any<PageRequest>())).thenReturn(listOf(msg1, msg2))
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, clientId)).thenReturn(null)
        whenever(messageRepository.countUnreadAfterCursor(eq(threadId), eq(clientId), any())).thenReturn(1)

        val result = chatService.getMessages(clientUser, bookingId, null, null)

        assertEquals(2, result.messages.size)
        assertTrue(result.messages[0].isMe) // client sent msg1
        assertFalse(result.messages[1].isMe) // master sent msg2
        assertTrue(result.threadInfo.chatAvailable)
    }

    @Test
    fun `getMessages with afterMessageId returns only newer`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val cursorMsg = testMessage(thread, clientUser, "Old")
        val newMsg = testMessage(thread, masterUser, "New").also { setId(it, UUID.fromString("00000000-0000-0000-0000-000000000062")) }

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findById(messageId)).thenReturn(Optional.of(cursorMsg))
        whenever(messageRepository.findVisibleAfterCursor(eq(threadId), any(), eq(messageId), any(), any<PageRequest>())).thenReturn(listOf(newMsg))
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, clientId)).thenReturn(null)
        whenever(messageRepository.countUnreadAfterCursor(eq(threadId), eq(clientId), any())).thenReturn(0)

        val result = chatService.getMessages(clientUser, bookingId, messageId, null)

        assertEquals(1, result.messages.size)
        assertEquals("New", result.messages[0].message)
    }

    @Test
    fun `getMessages non-participant fails`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val outsider = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            chatService.getMessages(outsider, bookingId, null, null)
        }
    }

    // --- markRead tests ---

    @Test
    fun `markRead upserts cursor, subsequent unread is 0`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, clientId)).thenReturn(null)
        whenever(cursorRepository.save(any<ChatReadCursor>())).thenAnswer { it.arguments[0] }

        val result = chatService.markRead(clientUser, bookingId)

        assertEquals(0, result.count)
        verify(cursorRepository).save(argThat<ChatReadCursor> {
            this.threadId == threadId && this.userId == clientId
        })
    }

    @Test
    fun `markRead is idempotent`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val existingCursor = ChatReadCursor(threadId = threadId, userId = clientId, lastReadAt = fixedInstant.minusSeconds(60))

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, clientId)).thenReturn(existingCursor)
        whenever(cursorRepository.save(any<ChatReadCursor>())).thenAnswer { it.arguments[0] }

        val result = chatService.markRead(clientUser, bookingId)

        assertEquals(0, result.count)
        verify(cursorRepository).save(argThat<ChatReadCursor> {
            this.lastReadAt == fixedInstant
        })
    }

    // --- getUnreadCount ---

    @Test
    fun `getUnreadCount returns correct count`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(cursorRepository.findByThreadIdAndUserId(threadId, clientId)).thenReturn(null)
        whenever(messageRepository.countUnreadAfterCursor(eq(threadId), eq(clientId), any())).thenReturn(5)

        val result = chatService.getUnreadCount(clientUser, bookingId)
        assertEquals(5, result.count)
    }

    // --- reportMessage tests ---

    @Test
    fun `reportMessage creates SupportTicket with snapshot`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val message = testMessage(thread, masterUser, "Bad message")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findById(messageId)).thenReturn(Optional.of(message))
        whenever(supportTicketService.createTicket(any(), any())).thenReturn(mock())

        chatService.reportMessage(clientUser, bookingId, messageId)

        verify(supportTicketService).createTicket(eq(clientUser), argThat {
            this.type == com.qleex.support.enums.TicketType.COMPLAINT &&
                this.bookingId == bookingId &&
                this.message.contains("Bad message") &&
                this.category == com.qleex.support.enums.TicketCategory.SAFETY
        })
    }

    @Test
    fun `reportMessage cannot report own message`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        val thread = testThread(booking)
        val message = testMessage(thread, clientUser, "My message")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(threadRepository.findByBookingId(bookingId)).thenReturn(thread)
        whenever(messageRepository.findById(messageId)).thenReturn(Optional.of(message))

        assertThrows(BusinessRuleException::class.java) {
            chatService.reportMessage(clientUser, bookingId, messageId)
        }
    }
}
