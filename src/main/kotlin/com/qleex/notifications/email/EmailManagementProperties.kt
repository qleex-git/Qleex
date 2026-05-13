package com.qleex.notifications.email

import com.qleex.users.enums.Role
import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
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
@Validated
@ConfigurationProperties(prefix = "app.email.management")
data class EmailManagementProperties(
    /** Master switch. When false the EmailManagementController returns 404 on every route. */
    val enabled: Boolean = false,

    /**
     * Cooldown between successful email changes. 48 h default — protects against an
     * attacker with a stolen session rapid-swapping the email and locking out the owner
     * before the revert window can be used. Validation gate (`@Min(1)`) prevents an
     * operator from accidentally setting it to 0 and disabling the protection.
     */
    @field:Min(1)
    val changeCooldownHours: Long = 48,

    /**
     * Revert window — anchored to the moment the alert hit the OLD inbox, NOT to
     * change-confirm time. See plan §1.6 for the delay-attack rationale. Must be ≥1
     * (anything less is operationally useless: no human sees an alert in <1h).
     */
    @field:Min(1)
    val revertWindowHours: Long = 24,

    /**
     * OTP TTL for email-add and email-change verification flows. 5 min matches login OTP.
     * Must be ≥30s — sub-30s windows cause race conditions with normal user typing
     * latency on a 6-digit code.
     */
    @field:Min(30)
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
@Validated
@ConfigurationProperties(prefix = "app.email.required-for-booking")
data class EmailRequiredForBookingProperties(
    val enabled: Boolean = false,
    /** 0 = nobody, 100 = everybody. Narrows by stable hash of user-id. */
    @field:Min(0)
    val rolloutPercent: Int = 0,
    /** Empty = all roles. Comma-separated role names: e.g. "CLIENT,MASTER". */
    val allowlistRoles: List<Role> = emptyList(),
    /**
     * Empty = all cities. Lower-cased city slugs: "moscow,spb".
     *
     * **Footgun warning**: until [User] entity exposes a city field, [EmailRolloutGate]
     * cannot resolve a user's city → setting this property to ANY non-empty value
     * excludes EVERY user from the cohort, silently defeating the rollout. Leave
     * empty until the User schema gains a city column AND [EmailRolloutGate.userCity]
     * returns it. The gate logs WARN at first use if this is non-empty.
     */
    val allowlistCities: List<String> = emptyList(),
    /**
     * UUIDs of users explicitly exempted regardless of cohort (VIP escape valve).
     * `Set` not `List` — `userId in denylist` becomes O(1) on the booking-create
     * hot path even at 1000+ entries.
     */
    val denylistUserIds: Set<UUID> = emptySet(),
)

/**
 * `app.email.required-for-payment.*` — separate flag from booking so the payments
 * cutover has independent rollback. Same shape as `required-for-booking`.
 */
@Validated
@ConfigurationProperties(prefix = "app.email.required-for-payment")
data class EmailRequiredForPaymentProperties(
    val enabled: Boolean = false,
    @field:Min(0)
    val rolloutPercent: Int = 0,
    val allowlistRoles: List<Role> = emptyList(),
    val allowlistCities: List<String> = emptyList(),
    val denylistUserIds: Set<UUID> = emptySet(),
)
