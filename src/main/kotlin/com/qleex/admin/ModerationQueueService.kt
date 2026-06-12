package com.qleex.admin

import com.qleex.admin.dto.ModerationQueueDto
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.OffsetDateTime

@Service
class ModerationQueueService(
    private val em: EntityManager,
    private val abuseReportService: com.qleex.trust.AbuseReportService,
) {
    @Transactional(readOnly = true)
    fun getQueue(): ModerationQueueDto {
        @Suppress("UNCHECKED_CAST")
        val portfolio = em.createNativeQuery(
            """
            SELECT COUNT(*) FILTER (WHERE moderation_status = 'PENDING'),
                   COUNT(*) FILTER (WHERE moderation_status = 'REJECTED'),
                   MIN(created_at) FILTER (WHERE moderation_status = 'PENDING')
            FROM master_portfolio_photos
            """.trimIndent(),
        ).singleResult as Array<Any?>

        @Suppress("UNCHECKED_CAST")
        val reviews = em.createNativeQuery(
            """
            SELECT COUNT(*) FILTER (WHERE moderation_status = 'PENDING_REVIEW'),
                   MIN(created_at) FILTER (WHERE moderation_status = 'PENDING_REVIEW')
            FROM reviews
            """.trimIndent(),
        ).singleResult as Array<Any?>

        return ModerationQueueDto(
            portfolioPending = (portfolio[0] as Number).toLong(),
            portfolioRejected = (portfolio[1] as Number).toLong(),
            portfolioOldestPendingAt = toInstant(portfolio[2]),
            reviewsPending = (reviews[0] as Number).toLong(),
            reviewsOldestPendingAt = toInstant(reviews[1]),
            abuseReportsOpen = abuseReportService.openCount(),
        )
    }

    private fun toInstant(v: Any?): Instant? = when (v) {
        null -> null
        is Instant -> v
        is java.sql.Timestamp -> v.toInstant()
        is OffsetDateTime -> v.toInstant()
        else -> null
    }
}
