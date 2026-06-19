package com.qleex.chat.ws

import com.qleex.bookings.repository.BookingRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import java.security.Principal
import java.util.UUID

/**
 * Relays ephemeral "typing…" signals between the two participants of a booking thread. Inbound
 * STOMP only (never persisted). Loaded only when realtime is enabled (so SimpMessagingTemplate
 * exists). The sender is the authenticated principal (userId, set by the CONNECT interceptor);
 * we verify they actually belong to the booking before relaying, then push to the OTHER party.
 */
@Controller
@ConditionalOnProperty(name = ["app.chat.realtime.enabled"], havingValue = "true")
class ChatTypingController(
    private val messagingTemplate: SimpMessagingTemplate,
    private val bookingRepository: BookingRepository,
) {
    @MessageMapping("/chat/{bookingId}/typing")
    @Transactional(readOnly = true)
    fun typing(@DestinationVariable bookingId: UUID, principal: Principal?) {
        val senderId = principal?.name?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return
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
