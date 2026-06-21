package com.qleex.chat

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.dto.SendChatMessageDto
import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.entity.ChatMessage
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.security.access.AccessDeniedException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatServiceRelationshipTest {

    @Mock lateinit var threadRepository: com.qleex.chat.repository.BookingChatThreadRepository
    @Mock lateinit var messageRepository: com.qleex.chat.repository.ChatMessageRepository
    @Mock lateinit var cursorRepository: com.qleex.chat.repository.ChatReadCursorRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var outboxService: com.qleex.common.outbox.OutboxService
    @Mock lateinit var supportTicketService: com.qleex.support.SupportTicketService
    @Mock lateinit var redisTemplate: StringRedisTemplate
    @Mock lateinit var storageService: com.qleex.storage.StorageService
    @Mock lateinit var prefRepository: com.qleex.chat.entity.ChatThreadPrefRepository
    @Mock lateinit var masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository
    @Mock lateinit var chatBlockService: com.qleex.chat.block.ChatBlockService
    @Mock lateinit var relationshipChatPolicy: RelationshipChatPolicy
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var userRepository: com.qleex.users.repository.UserRepository
    @Mock lateinit var valueOps: ValueOperations<String, String>

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val threadId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val messageId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Аня")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, name = "Мастер")
    private val strangerUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000ff"), role = Role.CLIENT)
    private val clock = Clock.fixed(Instant.parse("2026-06-01T08:00:00Z"), ZoneOffset.UTC)

    private fun service(enabled: Boolean) = ChatService(
        threadRepository, messageRepository, cursorRepository, bookingRepository, BookingChatPolicy(),
        outboxService, supportTicketService, redisTemplate, storageService, prefRepository, clock,
        masterProfileRepository = masterProfileRepository, chatBlockService = chatBlockService,
        pairChatFlag = PairChatFeatureFlag(PairChatProperties(enabled = enabled)),
        relationshipChatPolicy = relationshipChatPolicy, auditService = auditService, userRepository = userRepository,
    )

    private fun masterProfile(): MasterProfile {
        val p = MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "UTC")
        TestIdHelper.setId(p, masterProfileId)
        return p
    }

    private fun relationshipThread(): BookingChatThread =
        BookingChatThread(masterUser = masterUser, client = clientUser).also { TestIdHelper.setId(it, threadId) }

    @BeforeEach
    fun setUp() {
        lenient().whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        lenient().whenever(valueOps.increment(any<String>())).thenReturn(1L)
        lenient().whenever(messageRepository.save(any<ChatMessage>())).thenAnswer { inv ->
            (inv.arguments[0] as ChatMessage).also { TestIdHelper.setId(it, messageId) }
        }
        lenient().whenever(threadRepository.save(any<BookingChatThread>())).thenAnswer { inv ->
            (inv.arguments[0] as BookingChatThread).also { if (it.id == null) TestIdHelper.setId(it, threadId) }
        }
    }

    private fun dto(text: String = "Привет") = SendChatMessageDto(message = text)

    @Test
    fun `sendDirectMessage is unavailable when the flag is off`() {
        assertThrows(BusinessRuleException::class.java) {
            service(enabled = false).sendDirectMessage(masterUser, clientId, dto())
        }
        verify(threadRepository, never()).save(any<BookingChatThread>())
    }

    @Test
    fun `sendDirectMessage 403 when there is no prior relationship`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(masterProfile())
        whenever(relationshipChatPolicy.canInitiate(masterUserId, masterProfileId, clientId)).thenReturn(false)

        assertThrows(AccessDeniedException::class.java) {
            service(enabled = true).sendDirectMessage(masterUser, clientId, dto())
        }
        verify(threadRepository, never()).save(any<BookingChatThread>())
    }

    @Test
    fun `sendDirectMessage opens the thread, audits the initiate, and publishes a bookingless event`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(masterProfile())
        whenever(relationshipChatPolicy.canInitiate(masterUserId, masterProfileId, clientId)).thenReturn(true)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))
        whenever(threadRepository.findByMasterUserIdAndClientIdAndBookingIsNull(masterUserId, clientId)).thenReturn(null)

        service(enabled = true).sendDirectMessage(masterUser, clientId, dto())

        // opened: a CHAT_PAIR_INITIATED audit row is written exactly once (save() also fires for denorm — not a reliable signal)
        verify(auditService).log(
            eq("CHAT_PAIR_INITIATED"), eq(masterUserId), eq("CHAT_THREAD"),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
        verify(outboxService).publish(argThat<com.qleex.common.outbox.DomainEvent> {
            this is com.qleex.common.outbox.DomainEvent.ChatMessageSent && data.bookingId == null && data.serviceName == null
        })
    }

    @Test
    fun `sendDirectMessage reuses an existing thread without re-auditing`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(masterProfile())
        whenever(relationshipChatPolicy.canInitiate(masterUserId, masterProfileId, clientId)).thenReturn(true)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))
        whenever(threadRepository.findByMasterUserIdAndClientIdAndBookingIsNull(masterUserId, clientId)).thenReturn(relationshipThread())

        service(enabled = true).sendDirectMessage(masterUser, clientId, dto())

        // reused: no initiate audit (the thread already existed)
        verify(auditService, never()).log(
            eq("CHAT_PAIR_INITIATED"), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
        verify(outboxService).publish(any())
    }

    @Test
    fun `sendMessageByThread 403 for a non-participant`() {
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        assertThrows(AccessDeniedException::class.java) {
            service(enabled = true).sendMessageByThread(strangerUser, threadId, dto())
        }
        verify(messageRepository, never()).save(any<ChatMessage>())
    }

    @Test
    fun `sendMessageByThread blocked-after-open is rejected`() {
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        // isPairBlocked calls isBlockedBetween(clientId, masterUserId) — match that exact order.
        whenever(chatBlockService.isBlockedBetween(clientId, masterUserId)).thenReturn(true)
        assertThrows(BusinessRuleException::class.java) {
            service(enabled = true).sendMessageByThread(clientUser, threadId, dto())
        }
        verify(messageRepository, never()).save(any<ChatMessage>())
    }

    // ── threadId info / block / pref / report ──

    @Test
    fun `getThreadInfoByThread 403 for a non-participant`() {
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        assertThrows(AccessDeniedException::class.java) {
            service(enabled = true).getThreadInfoByThread(strangerUser, threadId)
        }
    }

    @Test
    fun `getThreadInfoByThread returns bookingless thread info for a participant`() {
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        val info = service(enabled = true).getThreadInfoByThread(clientUser, threadId)
        assertEquals(threadId, info.threadId)
        assertNull(info.bookingId)
    }

    @Test
    fun `blockPeer by threadId blocks the other participant (resolves via findById, not booking)`() {
        // resolveThreadByBookingOrThreadId tries findByBookingId first (null here), then findById.
        whenever(threadRepository.findByBookingId(threadId)).thenReturn(null)
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        service(enabled = true).blockPeer(masterUser, threadId)
        verify(chatBlockService).block(masterUserId, clientId)
    }

    @Test
    fun `toggleThreadPref by threadId resolves the relationship thread and persists the pref`() {
        whenever(threadRepository.findByBookingId(threadId)).thenReturn(null)
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        whenever(prefRepository.findByThreadIdAndUserId(threadId, masterUserId)).thenReturn(null)
        whenever(prefRepository.save(any<com.qleex.chat.entity.ChatThreadPref>())).thenAnswer { it.arguments[0] }
        val result = service(enabled = true).toggleThreadPref(masterUser, threadId, "mute")
        assertEquals(true, result["muted"])
    }

    @Test
    fun `reportMessageByThread 403 for a non-participant`() {
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(relationshipThread()))
        assertThrows(AccessDeniedException::class.java) {
            service(enabled = true).reportMessageByThread(strangerUser, threadId, messageId)
        }
        verify(supportTicketService, never()).createTicket(any(), any())
    }

    @Test
    fun `reportMessageByThread rejects reporting your own message`() {
        val thread = relationshipThread()
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(thread))
        whenever(messageRepository.findById(messageId)).thenReturn(Optional.of(reportableMessage(thread, sender = masterUser)))
        assertThrows(BusinessRuleException::class.java) {
            // master reports their own message
            service(enabled = true).reportMessageByThread(masterUser, threadId, messageId)
        }
        verify(supportTicketService, never()).createTicket(any(), any())
    }

    @Test
    fun `reportMessageByThread creates a SAFETY ticket linked to the thread`() {
        val thread = relationshipThread()
        whenever(threadRepository.findById(threadId)).thenReturn(Optional.of(thread))
        whenever(messageRepository.findById(messageId)).thenReturn(Optional.of(reportableMessage(thread, sender = masterUser)))
        // client reports the master's message
        service(enabled = true).reportMessageByThread(clientUser, threadId, messageId)
        verify(supportTicketService).createTicket(eq(clientUser), argThat { this.threadId == threadId && this.bookingId == null })
    }

    private fun reportableMessage(thread: BookingChatThread, sender: com.qleex.users.entity.User): ChatMessage =
        ChatMessage(thread = thread, sender = sender, message = "spam").also { TestIdHelper.setId(it, messageId) }
}
