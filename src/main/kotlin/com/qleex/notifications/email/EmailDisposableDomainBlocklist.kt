package com.qleex.notifications.email

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * PR-35 §9.3 row 5 — disposable-email-domain rejector. Catches the
 * lowest-friction attacker shape: signup with a "we'll throw it away
 * after 10 minutes" provider so any abuse trace evaporates with the
 * inbox. Doesn't stop a determined attacker who owns their own
 * domain, but raises the bar enough to filter the volumetric
 * background noise that other layers (per-/24 throttle, per-domain
 * throttle) would otherwise have to absorb.
 *
 * Feature-flagged OFF by default (`app.email.disposable-blocklist.enabled`).
 * Per plan §9.3 row 5: "Reject (when enabled)". Reasons to ship it
 * dark:
 *  - Disposable-provider naming churn — what's a throwaway domain
 *    today merges with a legitimate forwarding service tomorrow.
 *    Until we have a feed-refresh path, the embedded list is
 *    knowingly stale.
 *  - Some users legitimately use one-shot disposable addresses for
 *    privacy reasons (e.g., Apple Hide My Email derivative chains
 *    via custom-domain relays). The feature flag lets product turn
 *    the rejector on once we have data on legitimate-vs-abuse mix.
 *  - Hardcoded list maintenance — until we move to a refreshed feed
 *    (`disposable-email-domains` GitHub project, ~3k entries
 *    updated weekly), the curated ~40-entry set is a v1 baseline
 *    only.
 *
 * Defense chain when enabled:
 *  1. Turnstile (PR-8) — bot blocker.
 *  2. **EmailDisposableDomainBlocklist (THIS)** — in-memory set
 *     lookup, no Redis, cheapest possible reject.
 *  3. EmailIpBlockSignupThrottle (PR-34) — per-/24 (Redis).
 *  4. EmailDomainSignupThrottle (PR-30) — per-domain (Redis).
 *  5. EmailAbuseDetector (PR-8) — per-user (Redis).
 *  6. Step-up auth (change-request only).
 *
 * Order rationale: an in-memory `Set.contains` is faster than any
 * Redis round-trip, so this check goes BEFORE the throttles. Putting
 * it before Turnstile would be wrong: a legitimate user who picked
 * a disposable address should get a friendly "use a real email"
 * message, not a CAPTCHA-and-then-rejection two-step.
 *
 * HTTP status: `EMAIL_DISPOSABLE_DOMAIN_BLOCKED` maps to 400 Bad
 * Request (not 429) — this is "we don't accept this class of email,"
 * not "rate-limit." Clients fix it by entering a real address.
 *
 * Disabled-mode: the service still loads + the bean is wired into
 * the controller, but `recordAndCheck` returns immediately without
 * touching the set. Counter `email.disposable_blocklist.checked
 * {result=disabled}` increments so ops can see the rejector is
 * present-but-dark in the live system.
 */
@Service
class EmailDisposableDomainBlocklist(
    private val meterRegistry: MeterRegistry,
    @Value("\${app.email.disposable-blocklist.enabled:false}") private val enabled: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(EmailDisposableDomainBlocklist::class.java)

    /**
     * Reject [rawEmail] if its domain is in [DISPOSABLE_DOMAINS] AND
     * the feature flag is on. Throws [BusinessRuleException] with
     * [ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED] on reject.
     *
     * Malformed [rawEmail] (no `@`) → silent no-op. Validation is the
     * DTO's `@Email` annotation upstream.
     */
    fun recordAndCheck(rawEmail: String) {
        if (!enabled) {
            meterRegistry.counter(METRIC_CHECKED, "result", "disabled").increment()
            return
        }
        val domain = EmailCanonicalizer.extractDomain(rawEmail)
        if (domain == null) {
            meterRegistry.counter(METRIC_CHECKED, "result", "malformed").increment()
            return
        }
        if (domain in DISPOSABLE_DOMAINS) {
            meterRegistry.counter(METRIC_BLOCKED).increment()
            log.warn("EmailDisposableDomainBlocklist: rejecting domain={}", domain)
            throw BusinessRuleException(
                "Этот email-провайдер не поддерживается — укажите постоянный адрес",
                ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED,
            )
        }
        meterRegistry.counter(METRIC_CHECKED, "result", "ok").increment()
    }

    companion object {
        const val METRIC_CHECKED = "email.disposable_blocklist.checked"
        const val METRIC_BLOCKED = "email.disposable_blocklist.blocked"

        /**
         * Curated baseline list of known disposable-email providers.
         * v1: hardcoded, ~40 entries covering the highest-traffic
         * disposable services as of 2026. A follow-up PR can swap
         * this for a periodic refresh from the
         * `disposable-email-domains` GitHub feed (~3k entries
         * updated weekly).
         *
         * Adding an entry: domain must serve mail that is publicly
         * readable without authentication, OR that auto-expires
         * within 24 hours. Forwarding services (Apple Hide My
         * Email, Firefox Relay, SimpleLogin) do NOT belong here —
         * they're privacy-preserving aliases for real inboxes, not
         * throwaway accounts.
         *
         * Removing an entry: only after manual verification that
         * the domain is no longer disposable (e.g., acquired by a
         * different provider, retired, or pivoted to a legitimate
         * service).
         */
        val DISPOSABLE_DOMAINS: Set<String> = setOf(
            // Mailinator family
            "mailinator.com", "mailinator.net", "mailinator2.com",
            // 10MinuteMail family
            "10minutemail.com", "10minutemail.net", "10minutemail.org", "30minutesmail.com",
            // Guerrilla Mail family
            "guerrillamail.com", "guerrillamail.net", "guerrillamail.org", "guerrillamail.de",
            "guerrillamailblock.com", "sharklasers.com", "grr.la", "pokemail.net", "spam4.me",
            // YOPmail family
            "yopmail.com", "yopmail.net", "yopmail.fr", "cool.fr.nf", "jetable.fr.nf",
            // Throwaway / temp family
            "throwawaymail.com", "getairmail.com", "maildrop.cc",
            "temp-mail.org", "temp-mail.io", "tempmail.com", "tempmail.dev",
            "tempmailaddress.com", "tempemail.com",
            "dispostable.com", "trashmail.com", "trashmail.de", "trashmail.net",
            "mintemail.com", "emailondeck.com", "moakt.com", "mohmal.com",
            "emailfake.com", "inboxbear.com", "harakirimail.com", "mvrht.net",
            "mailcatch.com", "mailnesia.com",
            // PR-35 review coverage gaps — high-traffic providers added
            // before the v1 list landed.
            "mail.tm", "mailtm.com", "fakeinbox.com", "mytemp.email",
            // Russian-market throwaway. `rambler.tempmail.ru` was in the
            // initial draft but dropped on review — the registrable
            // `tempmail.ru` two entries up already covers it, and the
            // rambler-namespaced subdomain confused readers into thinking
            // it was a Rambler product.
            "tempmail.ru",
        )
    }
}
