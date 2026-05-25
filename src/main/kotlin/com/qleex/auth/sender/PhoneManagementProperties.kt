package com.qleex.auth.sender

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * `app.phone.management.*` — top-level toggle for the phone-add / phone-change
 * endpoints introduced by Stage 3 of plan snazzy-swinging-river.md.
 *
 * **Two-flag gating**: this flag controls the new management surface. The
 * existing `app.auth.phone.enabled` (PHONE_AUTH_ENABLED) controls login OTP +
 * staff/client gating. Both must be `true` for `/me/phone/*` to be reachable —
 * if phone-auth is off there's no point exposing management.
 *
 * Default OFF. Flipping `enabled=true` exposes the controller; staff users are
 * always rejected at the service layer regardless of either flag.
 */
@Validated
@ConfigurationProperties(prefix = "app.phone.management")
data class PhoneManagementProperties(
    /** Master switch. False → controller returns 404 on every route (@ConditionalOnProperty). */
    val enabled: Boolean = false,

    /**
     * Cooldown between successful phone changes. 48 h default — protects against
     * an attacker with a stolen session rapid-swapping the phone and locking out
     * the owner before the revert window can be used. Same value as email-change
     * for consistency.
     */
    @field:Min(1)
    val changeCooldownHours: Long = 48,

    /**
     * Revert window — anchored to the moment the alert SMS hit the OLD number,
     * NOT to change-confirm time (defeats delay-attack). 24h user-decision, same
     * as email-change. SMS-cost = 1 alert SMS per swap (~₽1.5-3); operator gets
     * to roll back next morning if compromise happened overnight.
     */
    @field:Min(1)
    val revertWindowHours: Long = 24,

    /**
     * OTP TTL for phone-add and phone-change verification flows. 5 min matches
     * login OTP. SMS delivery latency on RU carriers is typically <30s; allow
     * full 5 min for the user to fish the SMS out of a noisy inbox.
     */
    @field:Min(30)
    val otpTtlSeconds: Long = 300,
)
