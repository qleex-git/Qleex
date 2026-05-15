package com.qleex.notifications.transport

import com.qleex.common.outbox.DomainEventType
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Staged-rollout gate for the Postbox transport. Mirrors the existing
 * `PaymentsFeatureFlag.require()` pattern.
 *
 * `app.email.feature.enabled-categories` is a comma-separated list of `DomainEventType`
 * names plus the synthetic `OTP` / `SECURITY` umbrellas. Categories present in the list
 * route through the **real** `EmailProvider` (Postbox in prod). Categories absent from the
 * list silently fall through to `MockEmailProvider` — no real send, just a log line.
 *
 * Production cutover plan (per `~/.claude/plans/wobbly-popping-parasol.md` § Staged rollout):
 *  1. `OTP` only.
 *  2. + `BOOKING_CONFIRMED, BOOKING_CANCELLED, REMINDER_24H, REMINDER_1H` (24-hour windows).
 *  3. + remaining transactional categories.
 *  4. Marketing categories — separate config-set + DNS work, future PR.
 *
 * Default is empty in non-prod profiles → MockEmailProvider for everything in dev / test / e2e.
 *
 * Bean discovery: registered via `@ConfigurationPropertiesScan` on `Application.kt`.
 * Adding `@Component` to a `@ConfigurationProperties` class makes Spring Boot 3.x pick the
 * component-bean route and skip the configuration-properties binding entirely, leaving
 * `enabledCategories` empty regardless of env. The `@Component` annotation is intentionally
 * absent here — verified locally with a smoke test against `EMAIL_FEATURE_ENABLED_CATEGORIES`.
 */
@ConfigurationProperties(prefix = "app.email.feature")
class EmailFeatureFlag {
    /**
     * Comma-separated allow-list. Spring binds this from the env / yml; the field is mutable
     * so the binding works without setter/getter ceremony, but treat it as effectively
     * read-only at runtime.
     */
    var enabledCategories: List<String> = emptyList()

    private val normalisedCategories: Set<String>
        get() = enabledCategories.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    /**
     * Whether the given event category routes through the production `EmailProvider`.
     * Caller's [com.qleex.notifications.delivery.EmailDeliveryService] uses this to decide
     * between the prod-active provider and `MockEmailProvider`.
     */
    fun isEnabled(category: String): Boolean {
        val cats = normalisedCategories
        return cats.contains(category.uppercase()) || cats.contains("ALL")
    }

    fun isEnabled(eventType: DomainEventType): Boolean = isEnabled(eventType.name)

    /** Convenience for OTP / magic-link / verify-link / security flows that don't have a [DomainEventType]. */
    fun isEnabledFor(syntheticCategory: SyntheticEmailCategory): Boolean = isEnabled(syntheticCategory.name)

    enum class SyntheticEmailCategory {
        OTP,
        MAGIC_LINK,
        EMAIL_CHANGE_VERIFY,
        SECURITY,           // password-changed, new-device-login
        DATA_EXPORT,        // 152-ФЗ data export ready
        ACCOUNT_DELETION,   // 152-ФЗ deletion confirmed
        ACCOUNT_WELCOME,    // first-email after signup (template account-welcome)
        PAYMENT_RECEIPT,    // 54-ФЗ
        REFUND_RECEIPT,     // 54-ФЗ
        TIP_RECEIPT,        // 54-ФЗ
        AFTERCARE,          // post-visit instructions
        // PR-12 — orphan-event templates wired in plan §3 batch 1.
        GIFT_CARD,          // gift-card-activated (recipient-side)
        WAITLIST,           // waitlist-slot-available (email leg of multi-channel handler)
        // PR-26 review-fix HIGH-2 — operator-initiated send-from-template
        // (plan §13.7). Gates the staged-rollout cutover for the ad-hoc
        // tool on the same flag matrix as the event-driven sends. Without
        // this, the endpoint would send real emails in staging where
        // `enabled-categories` is empty during a cutover dry-run, while
        // every event-driven path correctly skipped to MockEmailProvider.
        // Add `AD_HOC` to `enabled-categories` (or the umbrella `ALL`) to
        // enable the operator tool per environment.
        AD_HOC,
    }
}
