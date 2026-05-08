package com.qleex.notifications.engagement

import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.notifications.repository.NotificationDeliveryRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Persists Postbox engagement webhooks (Open / Click / Delivery) into [EmailEngagement] —
 * but ONLY when the recipient has `ConsentCategory.ANALYTICS` granted at the moment the
 * webhook arrives.
 *
 * This is the second of two privacy gates (the first is the Postbox configuration set —
 * `transactional-tracked` vs `transactional-untracked` — chosen at send time). Defence in
 * depth: a user who revokes consent between send and webhook still has their engagement event
 * dropped silently here even if Postbox somehow emitted it.
 *
 * `EmailEngagementRepository` is the table; the dispatch contract is invoked from
 * `PostboxWebhookEventDispatcher` (Task #7) via the optional bean lookup, so a future
 * cleanup that drops engagement persistence doesn't break the webhook hot path.
 */
@Service
class EmailEngagementService(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val engagementRepository: EmailEngagementRepository,
    private val consentService: ConsentService,
) {
    private val log = LoggerFactory.getLogger(EmailEngagementService::class.java)

    @Transactional
    fun recordIfConsented(
        providerMessageId: String,
        action: EngagementAction,
        occurredAt: Instant,
        userAgentShort: String?,
        countryCode: String?,
    ) {
        val delivery = deliveryRepository.findFirstByProviderMessageId(providerMessageId)
        if (delivery == null) {
            log.debug("Engagement webhook: no NotificationDelivery row for messageId={} — skipping", providerMessageId)
            return
        }

        // CONSENT GATE — invariant 1 of the email plan. Re-check at webhook time even though
        // the configuration set already gated emission, because the user might have revoked
        // ANALYTICS between send and webhook arrival.
        val analyticsMode = consentService.getEffectiveAnalyticsMode(userId = (delivery.user.id ?: error("delivery row references unsaved user")), deviceId = null)
        if (analyticsMode == AnalyticsConsentMode.OFF) {
            log.debug("Engagement webhook: user {} has revoked ANALYTICS consent — dropping {} for messageId={}", (delivery.user.id ?: error("delivery row references unsaved user")), action, providerMessageId)
            return
        }

        // Pull template + locale tags from the delivery row's persisted content (stored as
        // X-Qleex-* headers at send time). If absent (older row from before this PR), fall
        // back to "unknown" — better than failing the webhook handler.
        val template = delivery.eventType ?: "unknown"
        val locale = "ru" // TODO(#engagement-locale): pull X-Qleex-Locale from stored headers when available.

        engagementRepository.save(
            EmailEngagement(
                deliveryId = delivery.id ?: error("Persisted delivery row should always have an id"),
                providerMessageId = providerMessageId,
                userId = (delivery.user.id ?: error("delivery row references unsaved user")),
                template = template,
                locale = locale,
                action = action,
                userAgentShort = userAgentShort?.take(120),
                countryCode = countryCode?.take(2)?.uppercase(),
                occurredAt = occurredAt,
            ),
        )
    }
}
