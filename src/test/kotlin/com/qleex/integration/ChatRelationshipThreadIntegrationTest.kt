package com.qleex.integration

import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.auth.AccountContext
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest

/**
 * Real-Postgres validation of the V37 relationship-thread schema + the JPQL that mixes booking and
 * relationship threads (the unit tests mock the repository, so the LEFT JOIN / partial-unique /
 * CHECK are only exercised here).
 */
class ChatRelationshipThreadIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var threadRepository: BookingChatThreadRepository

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
}
