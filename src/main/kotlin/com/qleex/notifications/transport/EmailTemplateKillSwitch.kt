package com.qleex.notifications.transport

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Per-template kill-switch (plan §13.9). Lets ops disable a single email
 * template within ~60s without a redeploy when its rendering or delivery is
 * tanking sender reputation.
 *
 * Config shape (`application.yml`):
 * ```yaml
 * app:
 *   email:
 *     templates:
 *       enabled:
 *         booking-no-show: false       # disabled
 *         email-add-verify: true       # explicitly enabled
 *         # absent = enabled (default-true so adding a new template doesn't
 *         # require a config change to start sending)
 * ```
 *
 * Lookup is by the [OutgoingEmail.tags] key `"template"` populated by
 * [com.qleex.notifications.content.EmailTemplateRenderer]. Templates absent
 * from the map default to enabled — flipping a switch is opt-OUT, not opt-IN.
 *
 * Wired into [com.qleex.notifications.delivery.EmailDeliveryService.send]
 * BEFORE the suppression-list check so a flagged-off template short-circuits
 * even when the recipient is a non-suppressed address.
 *
 * `notification.email.template_killed{template}` counter fires for visibility.
 *
 * Bean discovery: `@ConfigurationPropertiesScan` on `Application.kt` (no
 * `@Component` per the same Spring Boot 3.x quirk documented on
 * [EmailFeatureFlag]).
 */
@ConfigurationProperties(prefix = "app.email.templates")
class EmailTemplateKillSwitch {
    /**
     * Map of `template-name` → `enabled` boolean. Spring binds the YAML map
     * directly. Mutable for binding mechanics; treat as read-only at runtime.
     */
    var enabled: Map<String, Boolean> = emptyMap()

    /**
     * @return false ONLY when an explicit `false` is configured for this
     *   template; absent map entries return true (default-enabled). Template
     *   names in YAML are kebab-case (`booking-no-show`) matching the MJML
     *   filename convention.
     */
    fun isTemplateEnabled(template: String?): Boolean {
        if (template == null) return true
        return enabled[template] ?: true
    }
}
