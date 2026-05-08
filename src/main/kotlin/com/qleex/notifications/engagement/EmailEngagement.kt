package com.qleex.notifications.engagement

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

enum class EngagementAction { OPEN, CLICK, DELIVERY }

/**
 * Per-event engagement log. Populated by [EmailEngagementService] from Postbox webhooks
 * ONLY when the recipient has `ConsentCategory.ANALYTICS` consent at webhook time.
 *
 * Privacy contract:
 *  - `userAgentShort` — first 120 chars of UA; never the full string.
 *  - `countryCode` — IP-derived ISO 3166-1 alpha-2 code; never the IP itself.
 *  - 90-day retention via the cleanup job.
 */
@Entity
@Table(name = "notification_email_engagement")
class EmailEngagement(
    @Column(name = "delivery_id", nullable = false)
    val deliveryId: UUID,

    @Column(name = "provider_message_id", nullable = false)
    val providerMessageId: String,

    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    @Column(name = "template", nullable = false)
    val template: String,

    @Column(name = "locale", nullable = false)
    val locale: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false)
    val action: EngagementAction,

    @Column(name = "user_agent_short")
    val userAgentShort: String? = null,

    @Column(name = "country_code", length = 2)
    val countryCode: String? = null,

    @Column(name = "occurred_at", nullable = false)
    val occurredAt: Instant,

    @Column(name = "received_at", nullable = false)
    val receivedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)

@Repository
interface EmailEngagementRepository : JpaRepository<EmailEngagement, UUID> {
    @Modifying
    @Transactional
    @Query("DELETE FROM EmailEngagement e WHERE e.receivedAt < :cutoff")
    fun deleteOlderThan(@Param("cutoff") cutoff: Instant): Int
}
