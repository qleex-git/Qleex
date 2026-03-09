package com.qleex.notifications.repository

import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface InboxNotificationRepository : JpaRepository<InboxNotification, UUID> {

    fun findAllByUserIdOrderByCreatedAtDesc(userId: UUID, pageable: Pageable): Page<InboxNotification>

    @Query("SELECT COUNT(n) FROM InboxNotification n WHERE n.user.id = :userId AND n.readAt IS NULL")
    fun countUnreadByUserId(@Param("userId") userId: UUID): Long

    @Modifying
    @Query("UPDATE InboxNotification n SET n.readAt = :now WHERE n.user.id = :userId AND n.readAt IS NULL")
    fun markAllReadByUserId(@Param("userId") userId: UUID, @Param("now") now: Instant): Int

    @Modifying
    @Query("UPDATE InboxNotification n SET n.readAt = :now WHERE n.id IN :ids AND n.user.id = :userId AND n.readAt IS NULL")
    fun markReadByIds(@Param("ids") ids: List<UUID>, @Param("userId") userId: UUID, @Param("now") now: Instant): Int

    @Modifying
    @Query("DELETE FROM InboxNotification n WHERE n.createdAt < :cutoff")
    fun deleteOlderThan(@Param("cutoff") cutoff: Instant): Int

    fun existsByUserIdAndTypeAndEntityId(userId: UUID, type: NotificationType, entityId: UUID): Boolean
}
