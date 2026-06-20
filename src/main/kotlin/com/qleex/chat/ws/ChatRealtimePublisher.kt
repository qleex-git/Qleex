package com.qleex.chat.ws

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Pushes real-time chat events to a specific user's WebSocket subscriptions, keyed by userId
 * (so two bookings with the same peer never cross-deliver). Always present; when realtime is
 * disabled (no [SimpMessagingTemplate] bean because [WebSocketConfig] didn't load) every call
 * is a no-op, so callers don't need to branch on the flag. A dropped socket must never fail the
 * outbox handler, so sends are wrapped defensively.
 */
@Component
class ChatRealtimePublisher(
    private val messagingTemplateProvider: ObjectProvider<SimpMessagingTemplate>,
) {
    private val log = LoggerFactory.getLogger(ChatRealtimePublisher::class.java)

    fun sendChatMessage(recipientId: UUID, payload: ChatMessageWsDto) =
        send(recipientId, "/queue/chat", payload)

    fun sendUnreadTotal(userId: UUID, count: Int) =
        send(userId, "/queue/unread", UnreadTotalWsDto(count = count))

    /** Tell [recipientId] (the message author) that the peer just read — refreshes their ✓✓. */
    fun sendReadReceipt(recipientId: UUID, payload: ReadReceiptWsDto) =
        send(recipientId, "/queue/read", payload)

    private fun send(userId: UUID, destination: String, payload: Any) {
        val template = messagingTemplateProvider.ifAvailable ?: return
        try {
            template.convertAndSendToUser(userId.toString(), destination, payload)
        } catch (e: Exception) {
            log.warn("WS push to {} {} failed: {}", userId, destination, e.message)
        }
    }
}
