package com.qleex.masters

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Kill-switch for master-profile moderation.
 *
 * `enabled` defaults **false** in code (safe-by-default for tests that don't set
 * it) but `application.yml` flips it ON by default
 * (`app.masters.moderation.enabled: ${MASTERS_MODERATION_ENABLED:true}`) — new
 * profiles go to PENDING and are hidden until an admin approves them.
 *
 * Flipping OFF (env `MASTERS_MODERATION_ENABLED=false`) is the emergency revert
 * to the legacy auto-publish-on-create behaviour WITHOUT a redeploy: subsequently
 * created profiles are saved APPROVED. It does NOT retroactively approve already
 * PENDING/REJECTED/BLOCKED rows — those still need an admin action (or a flag-ON
 * world). The public visibility predicate always requires APPROVED regardless of
 * the flag.
 *
 * Auto-registered via `@ConfigurationPropertiesScan` on Application.kt.
 */
@ConfigurationProperties(prefix = "app.masters.moderation")
data class MasterModerationProperties(
    val enabled: Boolean = false,
)
