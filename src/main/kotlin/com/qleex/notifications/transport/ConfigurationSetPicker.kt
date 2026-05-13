package com.qleex.notifications.transport

import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Single source of truth for selecting the Postbox configuration set per email send.
 *
 * Invariant 1 of the email plan (`~/.claude/plans/wobbly-popping-parasol.md`):
 * **Open / Click tracking is gated on explicit ANALYTICS consent.**
 *
 * The Postbox `TRANSACTIONAL_TRACKED` configuration set publishes Open / Click event-
 * notifications to Yandex Data Streams. `TRANSACTIONAL_UNTRACKED` emits only Bounce /
 * Complaint / Delivery — the events we need for deliverability regardless of consent.
 *
 * Picking the right set at send time is the **infrastructure-level** gate — a refactor
 * that drops the consent check here cannot accidentally enable tracking, because the
 * configuration set name is what tells Postbox whether to instrument the message.
 * `EmailEngagementService.recordIfConsented` is the second line of defence at webhook
 * time, but this is the primary gate.
 *
 * Extracted from `BookingEmailSmsNotificationHandler` so the invariant is named, has a
 * dedicated unit test (`ConsentGateAtSendTimeTest`), and can be reused by any future
 * send-path component without re-implementing the conditional.
 */
@Component
class ConfigurationSetPicker(
    private val consentService: ConsentService,
) {
    /**
     * @param userId the recipient's user id. The picker uses the user-level effective
     *   analytics consent (the per-user sentinel device id `user:<id>` per the consent
     *   model — see `feedback_audit_fix_quality` / W12 finding F94).
     * @return [ConfigurationSet.TRANSACTIONAL_TRACKED] when consent is `FULL`, otherwise
     *   [ConfigurationSet.TRANSACTIONAL_UNTRACKED] (covers `REDUCED`, `NONE`, and any
     *   future modes — fail-closed on unknown values).
     */
    fun forSend(userId: UUID): ConfigurationSet =
        if (consentService.getEffectiveAnalyticsMode(userId, deviceId = null) == AnalyticsConsentMode.FULL) {
            ConfigurationSet.TRANSACTIONAL_TRACKED
        } else {
            ConfigurationSet.TRANSACTIONAL_UNTRACKED
        }
}
