package com.qleex.clientnotes

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * T1.1 — off-platform STUB-contact capture. When enabled, a master may log a client by NAME ONLY
 * (no phone) via the walk-in flow → a STUB user with no auth identity (can't sign in), promotable
 * later (add a phone) or mergeable into an existing user.
 *
 * Default OFF: until flipped, a walk-in still requires a `clientId` or a `clientPhone` (the prior
 * behaviour). [maxActiveStubsPerMaster] bounds unbounded `users` growth from the name-only path
 * (anti-abuse). Auto-registered via `@ConfigurationPropertiesScan` on Application.kt. Mirrored on
 * the frontend by `NEXT_PUBLIC_OFF_PLATFORM_BOOK_ENABLED`.
 */
@Validated
@ConfigurationProperties(prefix = "app.clients.stub-contacts")
data class StubContactProperties(
    val enabled: Boolean = false,
    @field:Positive val maxActiveStubsPerMaster: Int = 1000,
    // T1.1 anti-abuse — burst throttle on the INTERACTIVE name-only walk-in path. [maxActiveStubsPerMaster]
    // above bounds the TOTAL; this bounds the RATE so a master can't spray name-only stubs in a tight loop.
    // Bulk import is exempt (flag-gated + preview/commit + the count cap govern it).
    @field:Positive val maxNameOnlyStubsPerMinute: Int = 20,
)
