package com.qleex.notifications.synthetic

import com.qleex.notifications.email.EmailCanaryProperties
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Fail-fast guard for [EmailSyntheticProperties] misconfiguration. Active on
 * every profile (not gated by @Profile) so test boot-contexts catch
 * regressions; the `enabled=false` short-circuit at the top keeps it silent
 * for the dominant case.
 *
 * Three bad states to catch BEFORE the @Scheduled fires:
 *   1. `enabled=true` with blank `recipient` — every fire would no-op with a
 *      warning, generating zero useful signal and silent monitor failure.
 *   2. `recipient == canaryProperties.recipient` — webhook bucketing relies
 *      on recipient match, so shared recipient breaks the SYNTHETIC vs CANARY
 *      separation. The two corpora would interleave in one set of metrics.
 *   3. `recipient` is a public-mail domain (gmail.com, mail.ru, yandex.ru,
 *      outlook.com) — a real user could register the same string, polluting
 *      delivery-event metrics with their actual lifecycle mail.
 */
@Component
class EmailSyntheticStartupValidator(
    private val properties: EmailSyntheticProperties,
    private val canaryProperties: EmailCanaryProperties,
) {
    private val log = LoggerFactory.getLogger(EmailSyntheticStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        if (!properties.enabled) {
            log.info(
                "EmailSyntheticStartupValidator: synthetic-template monitor DISABLED " +
                    "(app.email.synthetic.enabled=false). No daily probe will fire.",
            )
            return
        }

        val recipient = properties.recipient.trim()
        if (recipient.isEmpty()) {
            throw IllegalStateException(
                "app.email.synthetic.enabled=true but app.email.synthetic.recipient is blank. " +
                    "Set a controlled mailbox under qleex.com (e.g. synthetic@qleex.com) " +
                    "in Lockbox / env overlay before enabling the scheduler. See " +
                    "docs/runbooks/email-synthetic-monitor.md.",
            )
        }

        if (recipient.equals(canaryProperties.recipient.trim(), ignoreCase = true)) {
            throw IllegalStateException(
                "app.email.synthetic.recipient (=$recipient) MUST be distinct from " +
                    "app.email.canary.recipient. Shared recipient breaks the recipient-match " +
                    "bucketing in PostboxWebhookEventDispatcher — canary delivery-lag metrics " +
                    "and synthetic-template bounce metrics would interleave. Use a separate " +
                    "mailbox (e.g. canary@qleex.com vs synthetic@qleex.com).",
            )
        }

        val domain = recipient.substringAfter('@', missingDelimiterValue = "").lowercase()
        if (domain in PUBLIC_MAIL_DOMAINS) {
            throw IllegalStateException(
                "app.email.synthetic.recipient must NOT be on a public-mail domain " +
                    "(got: $domain). A real Qleex user signing up with the same string would " +
                    "have their bounce/complaint events bucketed into the synthetic-monitor " +
                    "metrics, polluting alerts. Use an engineering-controlled domain " +
                    "(typically qleex.com).",
            )
        }

        log.info(
            "EmailSyntheticStartupValidator: enabled=true, recipient={}, distinct from canary={}. OK.",
            recipient, canaryProperties.recipient,
        )
    }

    companion object {
        // Match-list is conservative — only the obvious public-mail giants where
        // a user-vs-monitoring collision is realistic. A miss here is recoverable
        // (validator just doesn't catch it); a false positive blocks legitimate
        // engineering choice. Engineering-owned domains (qleex.com, qleex.ru)
        // are explicitly allowed.
        private val PUBLIC_MAIL_DOMAINS = setOf(
            "gmail.com",
            "googlemail.com",
            "mail.ru",
            "list.ru",
            "inbox.ru",
            "bk.ru",
            // Mail.ru Group aliases — separate strings but route to same
            // inbox-namespace. A user signing up with `mailbox.ru` collides
            // with the synthetic monitor's metric bucket the same way as
            // `mail.ru`. Review-fix M5 (2026-05-18).
            "mailbox.ru",
            "internet.ru",
            "yandex.ru",
            "yandex.com",
            "ya.ru",
            // Rambler Group — distinct MX from Mail.ru, but functionally
            // a public-mail provider with open signup. Tracked separately
            // in EmailDisposableDomainBlocklist; mirroring here for the
            // synthetic recipient deny-list.
            "rambler.ru",
            "outlook.com",
            "hotmail.com",
            "live.com",
            "icloud.com",
            "me.com",
        )
    }
}
