package com.qleex.notifications.email

import com.qleex.users.enums.Role
import org.springframework.boot.context.properties.ConfigurationProperties
import java.util.UUID

/**
 * `app.email.management.*` — top-level toggle for the email-add / email-change
 * endpoints introduced by `docs/plans/email-system.md` §1.
 *
 * Default OFF. Flipping `enabled=true` exposes the controllers + service surface
 * but does not by itself force any user behaviour change — the booking-create
 * guard lives behind a separate flag ([EmailRequiredForBookingProperties]) so
 * Phase 0 (endpoints live) can ship and bake without Phase 3 (hard-block) yet.
 */
@ConfigurationProperties(prefix = "app.email.management")
data class EmailManagementProperties(
    /** Master switch. When false the EmailManagementController returns 404 on every route. */
    val enabled: Boolean = false,

    /**
     * Cooldown between successful email changes. 48 h default — protects against an
     * attacker with a stolen session rapid-swapping the email and locking out the owner
     * before the revert window can be used.
     */
    val changeCooldownHours: Long = 48,

    /**
     * Revert window — anchored to the moment the alert hit the OLD inbox, NOT to
     * change-confirm time. See plan §1.6 for the delay-attack rationale.
     */
    val revertWindowHours: Long = 24,

    /**
     * OTP TTL for email-add and email-change verification flows. 5 min matches login OTP.
     */
    val otpTtlSeconds: Long = 300,
)

/**
 * `app.email.required-for-booking.*` — fractional gating for the booking-create
 * email-required guard.
 *
 * `enabled` is the master switch; `rolloutPercent` (0..100) further narrows the
 * cohort by stable user-id hash. `allowlistRoles` / `allowlistCities` further
 * restrict; `denylistUserIds` is an escape valve for VIP users who should never
 * be blocked even if everyone else is.
 *
 * Combined evaluation in [EmailRolloutGate].
 */
@ConfigurationProperties(prefix = "app.email.required-for-booking")
data class EmailRequiredForBookingProperties(
    val enabled: Boolean = false,
    /** 0 = nobody, 100 = everybody. Narrows by stable hash of user-id. */
    val rolloutPercent: Int = 0,
    /** Empty = all roles. Comma-separated role names: e.g. "CLIENT,MASTER". */
    val allowlistRoles: List<Role> = emptyList(),
    /** Empty = all cities. Lower-cased city slugs: "moscow,spb". */
    val allowlistCities: List<String> = emptyList(),
    /** UUIDs of users explicitly exempted regardless of cohort. */
    val denylistUserIds: List<UUID> = emptyList(),
)

/**
 * `app.email.required-for-payment.*` — separate flag from booking so the payments
 * cutover has independent rollback. Same shape as `required-for-booking`.
 */
@ConfigurationProperties(prefix = "app.email.required-for-payment")
data class EmailRequiredForPaymentProperties(
    val enabled: Boolean = false,
    val rolloutPercent: Int = 0,
    val allowlistRoles: List<Role> = emptyList(),
    val allowlistCities: List<String> = emptyList(),
    val denylistUserIds: List<UUID> = emptyList(),
)
