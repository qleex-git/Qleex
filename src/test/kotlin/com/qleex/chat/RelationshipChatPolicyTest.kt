package com.qleex.chat

import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.block.ChatBlockService
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RelationshipChatPolicyTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var chatBlockService: ChatBlockService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun policy() = RelationshipChatPolicy(bookingRepository, chatBlockService)

    @Test
    fun `canInitiate true only with a prior relationship and no block`() {
        whenever(bookingRepository.existsByMasterIdAndClientId(masterProfileId, clientId)).thenReturn(true)
        whenever(chatBlockService.isBlockedBetween(masterUserId, clientId)).thenReturn(false)
        assertTrue(policy().canInitiate(masterUserId, masterProfileId, clientId))
    }

    @Test
    fun `canInitiate false without a prior relationship`() {
        whenever(bookingRepository.existsByMasterIdAndClientId(masterProfileId, clientId)).thenReturn(false)
        assertFalse(policy().canInitiate(masterUserId, masterProfileId, clientId))
    }

    @Test
    fun `canInitiate false when the pair is blocked`() {
        whenever(bookingRepository.existsByMasterIdAndClientId(masterProfileId, clientId)).thenReturn(true)
        whenever(chatBlockService.isBlockedBetween(masterUserId, clientId)).thenReturn(true)
        assertFalse(policy().canInitiate(masterUserId, masterProfileId, clientId))
    }

    @Test
    fun `canInitiate queries the relationship with the MASTER PROFILE id, not the user id`() {
        // The guard must use MasterProfile.id; passing the master USER id would never match.
        whenever(bookingRepository.existsByMasterIdAndClientId(masterProfileId, clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterUserId, clientId)).thenReturn(false)
        assertTrue(policy().canInitiate(masterUserId, masterProfileId, clientId))
    }

    @Test
    fun `canReply false when blocked`() {
        whenever(chatBlockService.isBlockedBetween(masterUserId, clientId)).thenReturn(true)
        assertFalse(policy().canReply(masterUserId, clientId))
    }
}
