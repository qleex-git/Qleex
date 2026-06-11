package com.qleex.notifications.engagement

import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.notifications.delivery.templateFromEventType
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
        //
        // Mode mapping (matches frontend ConsentProvider semantics):
        //  - FULL    → record every Open / Click / Delivery event with userAgent + country.
        //  - REDUCED → drop per-event rows. The whole point of REDUCED is "aggregate-only,
        //              no per-user trail". Persisting an engagement row keyed on userId
        //              would violate that contract even if we anonymise the UA — the row
        //              itself ties an action to a person, which is what REDUCED forbids.
        //              Aggregate engagement (per-template open-rate %) is computed off the
        //              Postbox dashboard, not from this table.
        //  - OFF     → drop everything; same as REDUCED for this code path.
        val userId = delivery.user.id ?: error("delivery row references unsaved user")
        val analyticsMode = consentService.getEffectiveAnalyticsMode(userId = userId, deviceId = null)
        if (analyticsMode != AnalyticsConsentMode.FULL) {
            log.debug(
                "Engagement webhook: deliveryId={}, userId={}, consent mode is {} — dropping {} for messageId={} (only FULL persists per-event rows)",
                delivery.id, userId, analyticsMode, action, providerMessageId,
            )
            return
        }

        // Template name (hyphenated) mapped from the delivery's eventType so engagement
        // rows join cleanly against the X-Qleex-Template header / notification.email.
        // template{} metric / synthetic bucketing — all of which use the template name,
        // not the raw eventType. Locale from the recipient's preferred language — the
        // email is rendered in exactly that locale at send time (NotificationDelivery
        // doesn't persist X-Qleex-Locale, so this is the authoritative source).
        val template = delivery.eventType?.let { templateFromEventType(it) } ?: "unknown"
        val locale = delivery.user.preferredLanguage.tag

        engagementRepository.save(
            EmailEngagement(
                deliveryId = delivery.id ?: error("Persisted delivery row should always have an id"),
                providerMessageId = providerMessageId,
                userId = userId,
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
