package com.qleex.chat

import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.retention.dto.RebookReminderEventData
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * C2 — posts the "time to rebook" chat card off the existing REBOOK_REMINDER outbox event.
 * The dispatcher fans each event to every handler, so this runs ALONGSIDE
 * [com.qleex.retention.RebookNotificationHandler] (Telegram/push/inbox) without disturbing it.
 * Suppression (opt-out / quiet-hours / pair-block) + idempotency are handled in
 * [ChatAutoCardService]; this handler is just the wiring + payload parse.
 */
@Component
class ChatRebookCardHandler(
    private val autoCardService: ChatAutoCardService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(DomainEventType.REBOOK_REMINDER)

    override fun handle(type: DomainEventType, payload: String) = handle(type, payload, UUID(0, 0))

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        if (type != DomainEventType.REBOOK_REMINDER) return
        val data = objectMapper.readValue(payload, RebookReminderEventData::class.java)
        autoCardService.postRebookCard(data)
    }
}
