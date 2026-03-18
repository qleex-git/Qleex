package com.qleex.notifications.repository

import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface NotificationDeliveryRepository : JpaRepository<NotificationDelivery, UUID> {
    fun findByOutboxEventIdAndChannelAndUserId(
        outboxEventId: UUID,
        channel: NotificationChannel,
        userId: UUID,
    ): NotificationDelivery?

    fun existsByOutboxEventIdAndChannelAndUserId(
        outboxEventId: UUID,
        channel: NotificationChannel,
        userId: UUID,
    ): Boolean

    @Query(
        """
        SELECT d FROM NotificationDelivery d
        WHERE d.status = 'PENDING'
          AND d.nextRetryAt <= :now
          AND d.attempts < d.maxAttempts
        ORDER BY d.nextRetryAt ASC
        """
    )
    fun findRetryable(now: Instant, pageable: Pageable): List<NotificationDelivery>

    fun countByUserIdAndStatus(userId: UUID, status: DeliveryStatus): Long
}
