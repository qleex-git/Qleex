package com.qleex.notifications.repository

import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.enums.NotificationChannel
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface NotificationPreferenceRepository : JpaRepository<NotificationPreference, UUID> {
    fun findAllByUserId(userId: UUID): List<NotificationPreference>
    fun findByUserIdAndChannel(userId: UUID, channel: NotificationChannel): NotificationPreference?
}
