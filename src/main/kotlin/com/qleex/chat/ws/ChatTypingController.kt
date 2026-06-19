package com.qleex.chat.ws

import com.qleex.bookings.repository.BookingRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.Principal
import java.util.UUID

/**
 * Relays ephemeral "typing…" signals between the two participants of a booking thread.
 * Loaded only when realtime is enabled. The transactional participant lookup lives in
 * [ChatTypingRelayService] (controllers must stay free of @Transactional + repositories).
 */
@Controller
@ConditionalOnProperty(name = ["app.chat.realtime.enabled"], havingValue = "true")
class ChatTypingController(
    private val relayService: ChatTypingRelayService,
) {
    @MessageMapping("/chat/{bookingId}/typing")
    fun typing(@DestinationVariable bookingId: UUID, principal: Principal?) {
        val senderId = principal?.name?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return
        relayService.relayTyping(bookingId, senderId)
    }
}

@Service
@ConditionalOnProperty(name = ["app.chat.realtime.enabled"], havingValue = "true")
class ChatTypingRelayService(
    private val messagingTemplate: SimpMessagingTemplate,
    private val bookingRepository: BookingRepository,
) {
    /** Verify the sender belongs to the booking, then push a typing signal to the other party. */
    @Transactional(readOnly = true)
    fun relayTyping(bookingId: UUID, senderId: UUID) {
        val booking = bookingRepository.findById(bookingId).orElse(null) ?: return
        val clientId = booking.client.id
        val masterUserId = booking.master.user.id
        val recipientId = when (senderId) {
            clientId -> masterUserId
            masterUserId -> clientId
            else -> return // not a participant — ignore
        } ?: return

        messagingTemplate.convertAndSendToUser(
            recipientId.toString(),
            "/queue/typing",
            TypingWsDto(bookingId = bookingId, userId = senderId, typing = true),
        )
    }
}
