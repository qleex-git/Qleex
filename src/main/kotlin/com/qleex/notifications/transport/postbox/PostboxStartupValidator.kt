package com.qleex.notifications.transport.postbox

import com.qleex.notifications.transport.EmailProvider
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.annotation.Profile
import org.springframework.context.event.EventListener
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * Mirrors the existing `OtpCodeService` / `SmsSenderStartupValidator` pattern: refuses to
 * start the application in a non-test profile when the Postbox transport could plausibly be
 * the active `EmailProvider` but its credentials are missing.
 *
 * What this catches:
 *  - Operator pasted only `POSTBOX_ACCESS_KEY` and forgot `POSTBOX_SECRET_KEY`.
 *  - Lockbox secret rotated but the new value never reached the deployed `.env`.
 *  - Webhook HMAC secret missing — causes silent webhook 401 storms in prod.
 *
 * What this does NOT catch (intentional — different layer):
 *  - Wrong access key (only Postbox API call resolves that). Resilience4j circuit-breaker +
 *    `notification.email.template{status=PERMANENT_PROVIDER}` Micrometer alert handle this
 *    in flight.
 *
 * Profile expression `!local & !test & !e2e` — same shape as `YandexPostboxEmailProvider`
 * so the validator activates exactly when the Postbox provider does. Qleex does NOT use an
 * explicit `prod` profile name; production deploys run with no `spring.profiles.active` flag,
 * staging runs with `staging`. The earlier `@Profile("prod","staging")` would have left the
 * validator silently inactive in production — a partially-configured Postbox would have
 * appeared to boot fine and 5xx'd at first real send.
 */
@Component
@Profile("!local & !test & !e2e")
class PostboxStartupValidator
    @Autowired
    constructor(
        private val properties: PostboxProperties,
        private val environment: Environment,
        private val activeEmailProvider: EmailProvider,
        // Audit-A3 — unsubscribe HMAC secret guard. The previous discipline
        // checked the secret only inside `EmailManagementService.init` and
        // ONLY when `management.enabled=true`. But every booking-email send
        // mints an unsubscribe URL through `UnsubscribeTokenService` which
        // signs with this same secret — independent of the management flag.
        // A blank secret produces a deterministic-but-forgeable HMAC; an
        // attacker who knows `(userId, SuppressionCategory)` could craft a
        // valid unsubscribe token without ever reading the secret. The
        // validator now refuses to start the Postbox transport without it.
        private val unsubscribeProperties: UnsubscribeProperties,
    ) {
        private val log = LoggerFactory.getLogger(PostboxStartupValidator::class.java)

        @EventListener(ApplicationReadyEvent::class)
        fun validate() {
            val activeProfiles = environment.activeProfiles.toList()
            val providerName = activeEmailProvider::class.simpleName ?: "<unknown>"

            if (providerName != "YandexPostboxEmailProvider") {
                log.info(
                    "PostboxStartupValidator: active EmailProvider is {} (not Postbox) on profiles {} — skipping credential check.",
                    providerName,
                    activeProfiles,
                )
                return
            }

            val missing = buildList {
                if (properties.accessKey.isBlank()) add("POSTBOX_ACCESS_KEY (app.email.postbox.access-key)")
                if (properties.secretKey.isBlank()) add("POSTBOX_SECRET_KEY (app.email.postbox.secret-key)")
                if (properties.webhookSecret.isBlank()) add("POSTBOX_WEBHOOK_HMAC_SECRET (app.email.postbox.webhook-secret)")
                if (unsubscribeProperties.secret.isBlank()) add("UNSUBSCRIBE_SECRET (app.unsubscribe.secret)")
            }

            if (missing.isNotEmpty()) {
                error(
                    "PostboxStartupValidator: refusing to start with missing credentials on profiles $activeProfiles. " +
                        "Set: ${missing.joinToString(", ")}. " +
                        "Source the values from Yandex Lockbox `qleex-prod-app-env` (see docs/ops-checklists/postbox.md).",
                )
            }

            log.info(
                "PostboxStartupValidator: Postbox transport active on profiles {} — credentials present (access-key length={}).",
                activeProfiles,
                properties.accessKey.length,
            )
        }
    }
