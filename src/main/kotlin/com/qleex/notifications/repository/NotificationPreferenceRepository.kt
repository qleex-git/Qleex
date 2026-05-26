package com.qleex.notifications.repository

import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.enums.NotificationChannel
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface NotificationPreferenceRepository : JpaRepository<NotificationPreference, UUID> {
    fun findAllByUserId(userId: UUID): List<NotificationPreference>
    fun findByUserIdAndChannel(userId: UUID, channel: NotificationChannel): NotificationPreference?

    // Stage 5 — bulk fan-out: single batched SELECT for §11.5 campaigns.
    fun findAllByUserIdInAndChannel(
        userIds: Collection<UUID>,
        channel: NotificationChannel,
    ): List<NotificationPreference>

    // Stage 5 — explicit purge on account deletion. Required even if FK
    // CASCADE is in place (Stage 3 lesson: soft-delete pattern still needs
    // explicit cleanup to avoid orphaned rows).
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM NotificationPreference p WHERE p.user.id = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
