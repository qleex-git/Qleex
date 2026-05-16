package com.qleex.notifications

import com.qleex.notifications.email.MarketingConsentGate
import com.qleex.notifications.transport.postbox.PostboxWebhookEventDispatcher
import com.qleex.retention.enums.SuppressionCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PR-40 §audit-2026-05-16 — CI guards pinning the three independently-
 * maintained marketing-category sets that MUST stay in lock-step:
 *
 *  1. [MarketingConsentGate.MARKETING_EVENT_TYPES] — the gate's allow-
 *     list of DomainEventType names that require explicit consent
 *     under 38-ФЗ.
 *  2. [PostboxWebhookEventDispatcher.MARKETING_SUPPRESSION_MAPPING] —
 *     the webhook unsubscribe-click handler's translation from event
 *     name to [SuppressionCategory].
 *  3. [SuppressionCategory] enum itself.
 *
 * These three are different concerns (consent gate / opt-out routing /
 * storage taxonomy) maintained by three different code paths.
 * Historically a fourth marketing template would have required edits
 * to all three with no compile-time link. A PR that updated only one
 * or two would silently allow:
 *   - A marketing send that bypassed consent (gate set missing entry)
 *   - A marketing send the user opted out of but couldn't unsubscribe
 *     from the right SuppressionCategory (mapping missing entry)
 *   - A consent enforced for an event that has no opt-out target
 *     (enum missing entry)
 *
 * This test pins all three to be 1:1.
 */
class MarketingCategoryWiringTest {

    /**
     * eventTypes that are mapped in MARKETING_SUPPRESSION_MAPPING but
     * are NOT DomainEventType-derived. These bypass the gate's
     * MARKETING_EVENT_TYPES set (which is typed `Set<DomainEventType>`)
     * and are subject to dedicated consent checks in the worker.
     */
    private val EMAIL_CAMPAIGN_KEYS: Set<String> = setOf("EMAIL_CAMPAIGN_SEND")

    @Test
    fun `gate marketing event types match webhook suppression mapping keys 1 to 1`() {
        val gateEvents = MarketingConsentGate.MARKETING_EVENT_TYPES.map { it.name }.toSet()
        // PR-§11.5 — campaigns use eventType="EMAIL_CAMPAIGN_SEND" which is NOT a
        // DomainEventType (admin-driven sends bypass outbox) and is gated via
        // `MarketingConsentGate.mayReceiveCampaign(userId)`, not the DomainEventType
        // allow-list. Exclude it from the bidirectional-equality check; a separate
        // test below pins its specific mapping target.
        val mappingKeys = PostboxWebhookEventDispatcher.MARKETING_SUPPRESSION_MAPPING.keys -
            EMAIL_CAMPAIGN_KEYS

        assertEquals(
            gateEvents, mappingKeys,
            "MarketingConsentGate.MARKETING_EVENT_TYPES and " +
                "PostboxWebhookEventDispatcher.MARKETING_SUPPRESSION_MAPPING (minus campaign-special " +
                "entries) must contain the SAME event type names. " +
                "Adding a DomainEventType marketing template requires updating BOTH.",
        )
    }

    @Test
    fun `campaign-special eventType maps to PROMO_CAMPAIGNS`() {
        // PR-§11.5 — admin marketing-stream campaigns. The worker sets
        // NotificationDelivery.eventType to "EMAIL_CAMPAIGN_SEND" (the constant
        // EmailCampaignBatchProcessor.CAMPAIGN_EVENT_TYPE). Postbox one-click
        // unsubscribe webhooks need this mapping; without it, opt-outs from
        // campaign emails are silently dropped — 38-ФЗ compliance gap.
        assertEquals(
            SuppressionCategory.PROMO_CAMPAIGNS,
            PostboxWebhookEventDispatcher.MARKETING_SUPPRESSION_MAPPING["EMAIL_CAMPAIGN_SEND"],
            "EMAIL_CAMPAIGN_SEND must route List-Unsubscribe to PROMO_CAMPAIGNS bucket.",
        )
    }

    @Test
    fun `webhook suppression mapping has no dead entries — every mapped category exists in the enum`() {
        // Asserts "no dead mapping entries" rather than the stricter
        // "every SuppressionCategory value is mapped" — a future PR
        // could legitimately add an SMS-channel SuppressionCategory
        // that has no email eventType counterpart, and that should
        // not break this email-side guard. PR-40 review MED-2.
        val mappingTargets = PostboxWebhookEventDispatcher.MARKETING_SUPPRESSION_MAPPING.values.toSet()
        val enumValues = SuppressionCategory.values().toSet()

        val orphaned = mappingTargets - enumValues
        assertTrue(
            orphaned.isEmpty(),
            "MARKETING_SUPPRESSION_MAPPING references SuppressionCategory values that no longer exist: $orphaned. " +
                "Likely cause: a SuppressionCategory was renamed/removed but its mapping entry was not updated.",
        )
    }

    @Test
    fun `marketing event-type count is exactly 5 (plan §7-4 + §9-4 baseline)`() {
        // Pin against the plan's specified set so a future PR that adds
        // a sixth "drip campaign" template surfaces here as a deliberate
        // bar-raising decision, not a silent expansion of the marketing
        // surface.
        assertEquals(
            5, MarketingConsentGate.MARKETING_EVENT_TYPES.size,
            "Plan §7.4 lists exactly 5 marketing event types: " +
                "REBOOK_REMINDER, DAILY_SUMMARY, BIRTHDAY_GREETING, AFTERCARE_SENT, ABANDONED_BOOKING_RECOVERY. " +
                "Adding a 6th requires updating this test + the plan + product approval.",
        )
    }

    @Test
    fun `every gate event-type has a non-null webhook suppression category`() {
        // Defence-in-depth duplicate of the 1:1 test above, framed around
        // "no marketing send can land in an inbox without a corresponding
        // List-Unsubscribe target." Reads cleaner in a CI failure log.
        for (event in MarketingConsentGate.MARKETING_EVENT_TYPES) {
            val mapped = PostboxWebhookEventDispatcher.MARKETING_SUPPRESSION_MAPPING[event.name]
            assertTrue(
                mapped != null,
                "Marketing event ${event.name} (declared in MarketingConsentGate) has NO suppression-category " +
                    "mapping in PostboxWebhookEventDispatcher. A user receiving this email and clicking " +
                    "List-Unsubscribe would silently fail (eventType→null→no-op).",
            )
        }
    }
}
