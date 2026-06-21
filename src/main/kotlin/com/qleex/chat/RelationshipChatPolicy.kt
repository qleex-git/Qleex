package com.qleex.chat

import com.qleex.bookings.repository.BookingRepository
import com.qleex.chat.block.ChatBlockService
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Write policy for bookingless (pair-chat) threads — the relationship analogue of
 * [BookingChatPolicy] (which gates on a booking's status). Legal basis: a service-class 1:1 message
 * to an EXISTING client (prior relationship) under the PD consent accepted at signup — NOT marketing,
 * so no 38-ФЗ consent. The master must have a prior booking with the client and neither side may have
 * blocked the other. A client can only REPLY into a thread the master already opened.
 */
@Component
class RelationshipChatPolicy(
    private val bookingRepository: BookingRepository,
    private val chatBlockService: ChatBlockService? = null,
) {
    /**
     * May this master OPEN/initiate a direct chat with this client? Requires a prior relationship
     * (≥1 booking together) and no pair-block. NOTE: existsByMasterIdAndClientId takes the
     * MasterProfile id, NOT the master's User id — pass [masterProfileId].
     */
    fun canInitiate(masterUserId: UUID, masterProfileId: UUID, clientId: UUID): Boolean =
        bookingRepository.existsByMasterIdAndClientId(masterProfileId, clientId) &&
            !isBlocked(masterUserId, clientId)

    /** May either participant post into an EXISTING relationship thread? (Only the block can stop it.) */
    fun canReply(masterUserId: UUID, clientId: UUID): Boolean = !isBlocked(masterUserId, clientId)

    private fun isBlocked(masterUserId: UUID, clientId: UUID): Boolean =
        chatBlockService?.isBlockedBetween(masterUserId, clientId) == true
}
