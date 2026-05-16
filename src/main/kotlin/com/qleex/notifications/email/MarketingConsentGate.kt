package com.qleex.notifications.email

import com.qleex.common.outbox.DomainEventType
import com.qleex.consent.ConsentService
import com.qleex.consent.enums.ConsentDecision
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * PR-38 §7.4 — 38-ФЗ marketing-consent gate. Russian advertising law
 * requires **explicit** opt-in for marketing emails: an `UNDECIDED`
 * consent counts as "no" by default, not "implicit yes." This gate
 * applies at the notification-handler layer, BEFORE a delivery row
 * is created, so a marketing-class event for a user without consent
 * leaves no trace except a `email.marketing_consent_gate` counter
 * increment + an INFO log line carrying userId + eventType. No audit
 * row is written here — ConsentService already records every consent
 * decision via its own audit trail; the gate enforces the decision,
 * it does not re-record it.
 *
 * Marketing categories (per plan §7.4):
 *   - REBOOK_REMINDER          — drip campaign for inactive clients
 *   - DAILY_SUMMARY            — master's daily booking digest
 *   - BIRTHDAY_GREETING        — annual greeting
 *   - AFTERCARE_SENT           — post-visit tips/instructions
 *   - ABANDONED_BOOKING_RECOVERY — recover started-but-unfinished bookings
 *
 * Transactional categories (BOOKING_CONFIRMED, password-changed, OTP,
 * receipts, etc.) are NOT in this set — they are essential to the
 * service the user signed up for and don't fall under 38-ФЗ's
 * advertising definition.
 *
 * Decision semantics — strict opt-in:
 *   - `GRANTED`   → allow send + `result=allowed` counter
 *   - `DENIED`    → block + `result=skipped_denied` counter + INFO log
 *   - `UNDECIDED` → block + `result=skipped_undecided` counter + INFO log
 *                   (38-ФЗ default-no)
 *
 * `DAILY_SUMMARY` is debatable as marketing — it's an operator's
 * own-business digest, arguably transactional. The plan flags it
 * anyway because the user's marketing-consent choice is the most
 * natural place for them to opt out of digest emails; product can
 * always extract DAILY_SUMMARY to its own NotificationPreference
 * slot later, at which point this gate should defer to that slot.
 */
@Service
class MarketingConsentGate(
    private val consentService: ConsentService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(MarketingConsentGate::class.java)

    /** True iff [eventType] is a marketing category per plan §7.4. */
    fun isMarketing(eventType: String): Boolean = eventType.uppercase() in MARKETING_EVENT_TYPE_NAMES

    /**
     * Check whether [userId] has explicitly granted marketing consent.
     * Side-effects (counter + INFO log on REJECT) fire on every call;
     * the caller uses the returned boolean to skip the send.
     *
     * Looking up by `userId` with `deviceId = null` is the user-scope
     * read path on ConsentService; it works for users who have any
     * recorded preference. A user with no preferences row at all
     * surfaces as UNDECIDED (the DTO's default) — which correctly
     * rejects under strict opt-in.
     *
     * **Caching note (PR-38 review MED-1)**: `ConsentService.getPreferences`
     * is NOT `@Cacheable` today (only `getEffectiveAnalyticsMode` is).
     * Each call hits Postgres. For per-event sends the cost is
     * negligible, but a batch blast — DAILY_SUMMARY runs across every
     * master each morning, REBOOK_REMINDER can be a multi-thousand-
     * recipient send — adds one query per recipient. If that becomes
     * a hot path, extend `@Cacheable` to `getPreferences` (or carve a
     * dedicated `getMarketingDecision(userId)` cache slot) before
     * scaling further.
     */
    fun mayReceiveMarketing(userId: UUID, eventType: String): Boolean {
        val decision = consentService.getPreferences(deviceId = null, userId = userId).marketing
        val tier = tierFor(eventType)
        val eventTag = eventType.uppercase()
        return when (decision) {
            ConsentDecision.GRANTED -> {
                meterRegistry.counter(METRIC_GATE, "result", "allowed", "event", eventTag).increment()
                true
            }
            ConsentDecision.DENIED -> {
                meterRegistry.counter(METRIC_GATE, "result", "skipped_denied", "event", eventTag).increment()
                log.info(
                    "MarketingConsentGate: skipping userId={} eventType={} — marketing DENIED",
                    userId, eventType,
                )
                false
            }
            ConsentDecision.UNDECIDED -> {
                // PR-40 §audit-T5 — two-tier marketing classification. STRICT
                // categories (REBOOK_REMINDER, BIRTHDAY_GREETING,
                // ABANDONED_BOOKING_RECOVERY) are drip outreach with no
                // immediate product utility — 38-ФЗ default-no applies. OPERATIONAL
                // categories (DAILY_SUMMARY, AFTERCARE_SENT) have direct
                // user-facing utility AT the moment they fire (master needs
                // today's bookings; client wants the post-visit instructions
                // they ARRIVED for) — UNDECIDED is treated as opt-in. Only
                // explicit DENIED blocks them. The PR-38 KDoc anticipated this
                // ("DAILY_SUMMARY is debatable as marketing... product can
                // always extract it to its own NotificationPreference slot");
                // this is the lighter-weight realisation that ships the
                // distinction without a schema change.
                if (tier == MarketingTier.OPERATIONAL) {
                    meterRegistry.counter(METRIC_GATE, "result", "allowed_undecided_operational", "event", eventTag).increment()
                    return true
                }
                meterRegistry.counter(METRIC_GATE, "result", "skipped_undecided", "event", eventTag).increment()
                log.info(
                    "MarketingConsentGate: skipping userId={} eventType={} — marketing UNDECIDED (38-ФЗ default-no, STRICT tier)",
                    userId, eventType,
                )
                false
            }
        }
    }

    /**
     * PR-§11.5 — campaign-stream variant of [mayReceiveMarketing].
     *
     * Campaigns are the strictest marketing surface: drip / promo / one-off
     * marketing blasts originated by admin operators. 38-ФЗ requires
     * explicit affirmative consent for advertising — UNDECIDED counts as
     * "no." Both DENIED and UNDECIDED block; only GRANTED allows.
     *
     * Why a dedicated method (not adding `PROMO_CAMPAIGN_SEND` to
     * [MARKETING_EVENT_TYPES]):
     *  - Campaigns don't have a DomainEventType (they're not outbox-driven;
     *    the campaign worker direct-sends).
     *  - Keeps the PR-40 wiring guard `MARKETING_EVENT_TYPES.size == 5`
     *    pinned to the plan §7.4 baseline; a 6th entry would force
     *    updating that test on a regulatory category the test was meant
     *    to lock down.
     *  - The OPERATIONAL tier doesn't apply: there is no "immediate
     *    user-utility" justification for a marketing campaign blast
     *    landing on an UNDECIDED user.
     *
     * Side effects: increments `email.marketing_consent_gate{result, event=CAMPAIGN}`.
     */
    fun mayReceiveCampaign(userId: UUID): Boolean {
        val decision = consentService.getPreferences(deviceId = null, userId = userId).marketing
        return when (decision) {
            ConsentDecision.GRANTED -> {
                meterRegistry.counter(METRIC_GATE, "result", "allowed", "event", "CAMPAIGN").increment()
                true
            }
            ConsentDecision.DENIED -> {
                meterRegistry.counter(METRIC_GATE, "result", "skipped_denied", "event", "CAMPAIGN").increment()
                log.info("MarketingConsentGate: skipping campaign send for userId={} — marketing DENIED", userId)
                false
            }
            ConsentDecision.UNDECIDED -> {
                meterRegistry.counter(METRIC_GATE, "result", "skipped_undecided", "event", "CAMPAIGN").increment()
                log.info(
                    "MarketingConsentGate: skipping campaign send for userId={} — marketing UNDECIDED (38-ФЗ default-no, STRICT tier)",
                    userId,
                )
                false
            }
        }
    }

    private fun tierFor(eventType: String): MarketingTier {
        val upper = eventType.uppercase()
        return when {
            OPERATIONAL_EVENT_TYPE_NAMES.contains(upper) -> MarketingTier.OPERATIONAL
            else -> MarketingTier.STRICT
        }
    }

    /**
     * PR-40 §audit-T5 — separates marketing categories by the immediate
     * user-utility they provide. STRICT applies 38-ФЗ default-no;
     * OPERATIONAL applies "DENIED blocks, anything else allows."
     */
    enum class MarketingTier { STRICT, OPERATIONAL }

    companion object {
        const val METRIC_GATE = "email.marketing_consent_gate"

        /**
         * Canonical marketing categories per plan §7.4. Typed against
         * the [DomainEventType] enum so a rename in the source-of-
         * truth enum fails the compile here too — review MED LOW-1.
         *
         * Adding entries: any new email family that would land in a
         * user's inbox without being essential to a service the user
         * signed up for.
         *
         * Removing entries: only after product confirms the category
         * is fully transactional (e.g., a redesigned daily-summary
         * that only fires on user-action-triggered events).
         */
        val MARKETING_EVENT_TYPES: Set<DomainEventType> = setOf(
            DomainEventType.REBOOK_REMINDER,
            DomainEventType.DAILY_SUMMARY,
            DomainEventType.BIRTHDAY_GREETING,
            DomainEventType.AFTERCARE_SENT,
            DomainEventType.ABANDONED_BOOKING_RECOVERY,
        )

        // Derived view for the public `isMarketing(eventType: String)` API.
        // The caller's `eventType: String` parameter doesn't change so the
        // method signature stays the same as v1; only the internal lookup
        // got the type-safety upgrade.
        private val MARKETING_EVENT_TYPE_NAMES: Set<String> =
            MARKETING_EVENT_TYPES.mapTo(mutableSetOf()) { it.name }

        /**
         * PR-40 — OPERATIONAL marketing tier: categories where the user
         * derives immediate utility from the send AT the moment it
         * fires. DAILY_SUMMARY is the master's morning-of business
         * digest; AFTERCARE_SENT delivers post-visit instructions the
         * client expects from their just-completed appointment. These
         * fail open under UNDECIDED — only an explicit DENIED blocks.
         *
         * Adding entries: only when product confirms the category meets
         * BOTH criteria — (a) immediate user utility (b) marginal harm
         * if fired without explicit consent (the user wouldn't be
         * surprised to receive it after the action they just took).
         */
        val OPERATIONAL_MARKETING_EVENT_TYPES: Set<DomainEventType> = setOf(
            DomainEventType.DAILY_SUMMARY,
            DomainEventType.AFTERCARE_SENT,
        )

        private val OPERATIONAL_EVENT_TYPE_NAMES: Set<String> =
            OPERATIONAL_MARKETING_EVENT_TYPES.mapTo(mutableSetOf()) { it.name }
    }
}
