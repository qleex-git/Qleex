package com.qleex.favorites

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.favorites.dto.FavoriteMilestoneData
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class FavoriteNotificationHandler(
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
    // Wave 2b.5 — single-recipient Telegram event (master); gated by
    // per-user dedup so an outbox retry doesn't double-fire the milestone
    // congratulations.
    private val telegramDedup: TelegramDeliveryDedup,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(DomainEventType.FAVORITE_MILESTONE)

    override fun handle(type: DomainEventType, payload: String) {}

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, FavoriteMilestoneData::class.java)
        telegramDedup.onceForUser(aggregateId, data.masterId, DomainEventType.FAVORITE_MILESTONE.name) {
            notificationService.notifyMasterFavoriteMilestone(data)
        }
    }
}
