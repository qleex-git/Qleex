package com.qleex.integration

import com.qleex.chat.ChatRetentionScheduler
import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.entity.ChatMessage
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.support.entity.SupportTicket
import com.qleex.support.enums.TicketType
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.auth.AccountContext
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Real-Postgres validation of the V37 relationship-thread schema + the JPQL that mixes booking and
 * relationship threads (the unit tests mock the repository, so the LEFT JOIN / partial-unique /
 * CHECK are only exercised here).
 */
class ChatRelationshipThreadIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var threadRepository: BookingChatThreadRepository
    @Autowired lateinit var messageRepository: ChatMessageRepository
    @Autowired lateinit var ticketRepository: SupportTicketRepository
    @Autowired lateinit var retentionScheduler: ChatRetentionScheduler

    private fun saveUsers(): Pair<User, User> {
        val masterUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val clientUser = userRepository.save(User(role = Role.CLIENT))
        return masterUser to clientUser
    }

    @Test
    fun `relationship thread is returned by findThreadsForUser for BOTH participants (LEFT JOIN)`() {
        val (master, client) = saveUsers()
        val thread = threadRepository.save(BookingChatThread(masterUser = master, client = client))

        val forMaster = threadRepository.findThreadsForUser(master.id!!, PageRequest.of(0, 500))
        val forClient = threadRepository.findThreadsForUser(client.id!!, PageRequest.of(0, 500))

        assertTrue(forMaster.any { it.id == thread.id }, "master sees the relationship thread")
        assertTrue(forClient.any { it.id == thread.id }, "client sees the relationship thread")
    }

    @Test
    fun `findByMasterUserIdAndClientIdAndBookingIsNull resolves the pair thread`() {
        val (master, client) = saveUsers()
        val saved = threadRepository.save(BookingChatThread(masterUser = master, client = client))

        val found = threadRepository.findByMasterUserIdAndClientIdAndBookingIsNull(master.id!!, client.id!!)
        assertNotNull(found)
        assertEquals(saved.id, found!!.id)
    }

    @Test
    fun `partial unique enforces one relationship thread per pair`() {
        val (master, client) = saveUsers()
        threadRepository.saveAndFlush(BookingChatThread(masterUser = master, client = client))

        // Second thread for the same (master, client) pair → ux_bct_relationship violation.
        org.junit.jupiter.api.assertThrows<DataIntegrityViolationException> {
            threadRepository.saveAndFlush(BookingChatThread(masterUser = master, client = client))
        }
    }

    @Test
    fun `scope CHECK rejects a thread with neither booking nor relationship participants`() {
        org.junit.jupiter.api.assertThrows<DataIntegrityViolationException> {
            threadRepository.saveAndFlush(BookingChatThread()) // booking=null, master/client=null
        }
    }

    @Test
    fun `retention purges an old bookingless message but spares one whose thread has an open ticket (V39)`() {
        val (master, client) = saveUsers()
        val old = Instant.now().minus(800, ChronoUnit.DAYS) // older than the 730-day cutoff

        // Thread A — old message, NO ticket → must be purged.
        val threadA = threadRepository.save(BookingChatThread(masterUser = master, client = client))
        val msgA = messageRepository.save(ChatMessage(thread = threadA, sender = master, message = "old spam A", createdAt = old))

        // Thread B — old message, an OPEN complaint linked to the THREAD → must survive.
        val master2 = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val threadB = threadRepository.save(BookingChatThread(masterUser = master2, client = client))
        val msgB = messageRepository.save(ChatMessage(thread = threadB, sender = master2, message = "old spam B", createdAt = old))
        ticketRepository.save(SupportTicket(author = client, thread = threadB, type = TicketType.COMPLAINT))

        retentionScheduler.deleteRowsAndCollectAttachmentKeys()

        assertFalse(messageRepository.findById(msgA.id!!).isPresent, "unprotected old message is purged")
        assertTrue(messageRepository.findById(msgB.id!!).isPresent, "message under an open thread-linked ticket survives")
    }
}
