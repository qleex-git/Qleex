package com.qleex.chat

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.entity.BookingChatThread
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
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.data.domain.Pageable
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ChatServiceInboxTest {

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

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Client Name")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, name = "Master Name")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun booking(id: UUID, status: BookingStatus = BookingStatus.CONFIRMED): Booking {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also { setId(it, masterId) }
        val svc = MasterService(master = profile, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
            .also { setId(it, UUID.randomUUID()) }
        return Booking(
            client = clientUser,
            master = profile,
            service = svc,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = svc.priceKopecks,
            depositPercentSnapshot = 20,
        ).also { setId(it, id) }
    }

    private fun thread(b: Booking, id: UUID, lastAt: Instant?, senderId: UUID?, preview: String?): BookingChatThread {
        val t = BookingChatThread(booking = b).also { setId(it, id) }
        t.lastMessageAt = lastAt
        t.lastMessageSenderId = senderId
        t.lastMessagePreview = preview
        t.lastMessageVisibility = "ALL"
        return t
    }

    @BeforeEach
    fun setUp() {
        chatService = ChatService(
            threadRepository, messageRepository, cursorRepository, bookingRepository,
            chatPolicy, outboxService, supportTicketService, redisTemplate, storageService, prefRepository, fixedClock,
        )
    }

    @Test
    fun `listInbox resolves peer as client when viewer is master`() {
        val bId = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
        val tId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
        val t = thread(booking(bId), tId, fixedInstant, clientId, "hi")

        whenever(threadRepository.findThreadsForUser(eq(masterUserId), any<Pageable>())).thenReturn(listOf(t))
        whenever(threadRepository.findAllByBookingIdIn(any())).thenReturn(listOf(t))
        whenever(cursorRepository.findAllByThreadIdInAndUserId(any(), eq(masterUserId))).thenReturn(emptyList())
        whenever(messageRepository.countUnreadAfterCursor(eq(tId), eq(masterUserId), any())).thenReturn(2)

        val page = chatService.listInbox(masterUser, 0, 30)

        assertEquals(1, page.rows.size)
        val row = page.rows[0]
        assertEquals(clientId, row.peerId)
        assertEquals("Client Name", row.peerName)
        assertEquals("Haircut", row.serviceName)
        assertEquals(2, row.unreadCount)
        assertFalse(row.lastMessageIsMine) // last message sender = client, viewer = master
        assertFalse(page.hasMore)
    }

    @Test
    fun `listInbox resolves peer as master when viewer is client and flags own last message`() {
        val bId = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
        val tId = UUID.fromString("00000000-0000-0000-0000-0000000000c2")
        val t = thread(booking(bId), tId, fixedInstant, clientId, "hi")

        whenever(threadRepository.findThreadsForUser(eq(clientId), any<Pageable>())).thenReturn(listOf(t))
        whenever(threadRepository.findAllByBookingIdIn(any())).thenReturn(listOf(t))
        whenever(cursorRepository.findAllByThreadIdInAndUserId(any(), eq(clientId))).thenReturn(emptyList())
        whenever(messageRepository.countUnreadAfterCursor(eq(tId), eq(clientId), any())).thenReturn(0)

        val page = chatService.listInbox(clientUser, 0, 30)

        val row = page.rows[0]
        assertEquals(masterUserId, row.peerId)
        assertEquals("Master Name", row.peerName)
        assertTrue(row.lastMessageIsMine) // last message sender = client, viewer = client
    }

    @Test
    fun `listInbox hasMore true when more than a page of threads exist`() {
        val threads = (0..30).map { // 31 threads
            val bId = UUID.randomUUID()
            thread(booking(bId), UUID.randomUUID(), fixedInstant.plusSeconds(it.toLong()), clientId, "m$it")
        }
        whenever(threadRepository.findThreadsForUser(eq(clientId), any<Pageable>())).thenReturn(threads)
        whenever(threadRepository.findAllByBookingIdIn(any())).thenReturn(threads)
        whenever(cursorRepository.findAllByThreadIdInAndUserId(any(), eq(clientId))).thenReturn(emptyList())
        whenever(messageRepository.countUnreadAfterCursor(any(), eq(clientId), any())).thenReturn(0)

        val page = chatService.listInbox(clientUser, 0, 30)
        assertEquals(30, page.rows.size)
        assertTrue(page.hasMore)
    }

    @Test
    fun `listInbox empty when no threads`() {
        whenever(threadRepository.findThreadsForUser(eq(clientId), any<Pageable>())).thenReturn(emptyList())
        val page = chatService.listInbox(clientUser, 0, 30)
        assertTrue(page.rows.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test
    fun `listInbox q filters by peer name`() {
        val t1 = thread(booking(UUID.randomUUID()), UUID.randomUUID(), fixedInstant, clientId, "hi")
        whenever(threadRepository.findThreadsForUser(eq(masterUserId), any<Pageable>())).thenReturn(listOf(t1))
        whenever(threadRepository.findAllByBookingIdIn(any())).thenReturn(listOf(t1))
        whenever(cursorRepository.findAllByThreadIdInAndUserId(any(), eq(masterUserId))).thenReturn(emptyList())
        whenever(messageRepository.countUnreadAfterCursor(any(), eq(masterUserId), any())).thenReturn(0)

        // peer for a master viewer is "Client Name" → matches "client", not "zzz".
        assertEquals(1, chatService.listInbox(masterUser, 0, 30, "client", null).rows.size)
        assertEquals(0, chatService.listInbox(masterUser, 0, 30, "zzz", null).rows.size)
    }

    @Test
    fun `toggleThreadPref archive flips archived flag`() {
        val b = booking(UUID.randomUUID(), BookingStatus.CONFIRMED)
        val t = thread(b, UUID.randomUUID(), fixedInstant, clientId, "hi")
        whenever(threadRepository.findByBookingId(b.id!!)).thenReturn(t)
        whenever(prefRepository.findByThreadIdAndUserId(any(), eq(clientId))).thenReturn(null)
        whenever(prefRepository.save(any<com.qleex.chat.entity.ChatThreadPref>())).thenAnswer { it.arguments[0] }

        val flags = chatService.toggleThreadPref(clientUser, b.id!!, "archive")
        assertEquals(true, flags["archived"])
    }

    @Test
    fun `getUnreadTotal delegates to repository`() {
        whenever(messageRepository.countUnreadTotalForUser(eq(clientId), any())).thenReturn(7)
        assertEquals(7, chatService.getUnreadTotal(clientUser).count)
    }
}
