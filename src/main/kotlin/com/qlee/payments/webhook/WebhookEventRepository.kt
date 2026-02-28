package com.qlee.payments.webhook

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface WebhookEventRepository : JpaRepository<WebhookEvent, UUID> {

    @Query("""
        SELECT e FROM WebhookEvent e
        WHERE e.processedAt IS NULL
          AND (e.nextRetryAt IS NULL OR e.nextRetryAt <= :now)
        ORDER BY e.receivedAt
        LIMIT 50
    """)
    fun findReadyForProcessing(now: Instant): List<WebhookEvent>
}
