package com.qleex.config

/**
 * Public client bootstrap config (`GET /api/v1/public/config`).
 *
 * Every field is an explicit, whitelisted boolean/string — never a raw flag map —
 * so the unauthenticated payload cannot leak unreleased internal feature names.
 */
data class PublicConfigDto(
    val featureFlags: FeatureFlagsDto,
    val killSwitches: KillSwitchesDto,
    val minSupportedAppVersion: MinAppVersionDto,
)

/**
 * Feature availability the client uses to decide which UI surfaces to render.
 * Sourced from the live flag beans / `*Properties` (single source of truth — same
 * values the rest of the backend gates on).
 */
data class FeatureFlagsDto(
    val paymentsEnabled: Boolean,
    val phoneAuthEnabled: Boolean,
    val telegramMiniAppEnabled: Boolean,
    val turnstileEnabled: Boolean,
    val phoneManagementEnabled: Boolean,
    val identityManagementEnabled: Boolean,
    val emailManagementEnabled: Boolean,
    val magicLinkEnabled: Boolean,
    /**
     * Реферальная программа. Независима от [paymentsEnabled]: механика может
     * работать раньше платёжного рельса, но выпущенная награда не тратится,
     * пока `paymentsEnabled=false` — интерфейс обязан сказать это прямо.
     */
    val referralEnabled: Boolean,
)

/**
 * Per-feature remote kill-switches — the fast incident lever. Sourced via
 * [com.qleex.featureflags.FeatureFlagService] (runtime-mutable under the Unleash
 * provider, ~10s; env provider needs redeploy). Safe defaults: money/auth-gating
 * features fail **closed** (`false`), reversible UI features fail **open** (`true`),
 * so a flag-provider outage degrades gracefully.
 */
data class KillSwitchesDto(
    val booking: Boolean,
    val chat: Boolean,
    val giftCards: Boolean,
    val payments: Boolean,
)

/** Minimum supported app version floors (semver). Client compares its own build. */
data class MinAppVersionDto(
    val soft: PlatformVersionsDto,
    val hard: PlatformVersionsDto,
)

data class PlatformVersionsDto(
    val ios: String,
    val android: String,
)
