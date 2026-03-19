package com.qleex.favorites

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.favorites.dto.FavoriteMilestoneData
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class FavoriteNotificationHandler(
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(DomainEventType.FAVORITE_MILESTONE)

    override fun handle(type: DomainEventType, payload: String) {}

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, FavoriteMilestoneData::class.java)
        notificationService.notifyMasterFavoriteMilestone(data)
    }
}
