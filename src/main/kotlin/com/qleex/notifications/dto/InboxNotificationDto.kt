package com.qleex.notifications.dto

import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import java.time.Instant
import java.util.UUID

data class InboxNotificationDto(
    val id: UUID,
    val type: NotificationType,
    val title: String,
    val body: String,
    val entityId: UUID?,
    val entityType: NotificationEntityType?,
    val read: Boolean,
    val createdAt: Instant,
) {
    companion object {
        fun from(n: InboxNotification) = InboxNotificationDto(
            id = n.id!!,
            type = n.type,
            title = n.title,
            body = n.body,
            entityId = n.entityId,
            entityType = n.entityType,
            read = n.readAt != null,
            createdAt = n.createdAt,
        )
    }
}
