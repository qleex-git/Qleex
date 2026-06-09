package com.qleex.favorites

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.favorites.dto.FavoriteMilestoneData
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.notifications.dispatch.DomainEventDispatchClassifier
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.enums.NotificationChannel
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
    // Phase A1 — dispatch gate. FAVORITE_MILESTONE is T3 (quiet-hours
    // applies, no category) — channel-off + quiet-hours respected.
    // Defaulted-last for test fixture compatibility.
    private val notificationDispatchService: NotificationDispatchService? = null,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(DomainEventType.FAVORITE_MILESTONE)

    override fun handle(type: DomainEventType, payload: String) {}

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        val data = objectMapper.readValue(payload, FavoriteMilestoneData::class.java)
        // Phase A1 dispatch gate — short-circuit перед dedup так чтобы
        // quiet-hours / channel-off не "съели" dedup row.
        val service = notificationDispatchService
        if (service != null) {
            val c = DomainEventDispatchClassifier.classify(DomainEventType.FAVORITE_MILESTONE.name)
            val decision = service.shouldDispatchPolicy(
                userId = data.masterId,
                channel = NotificationChannel.TELEGRAM,
                isSuppressible = c.isSuppressible,
                canSuppressByQuietHours = c.canSuppressByQuietHours,
                suppressionCategory = c.suppressionCategory,
                typeLabel = DomainEventType.FAVORITE_MILESTONE.name,
            )
            if (decision != NotificationDispatchService.Decision.SEND) return
        }
        telegramDedup.onceForUser(outboxEventId, data.masterId, DomainEventType.FAVORITE_MILESTONE.name) {
            notificationService.notifyMasterFavoriteMilestone(data)
        }
    }
}
