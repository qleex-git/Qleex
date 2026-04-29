package com.qleex.featureflags

/**
 * Runtime feature-flag lookup. Decouples flag-decision from the
 * underlying source (Spring properties today, Unleash later) so a
 * caller can write `flags.isEnabled("chaos.injector")` without caring
 * which provider answers.
 *
 * Two implementations:
 *   - [EnvFeatureFlagService] — reads Spring Environment. Default;
 *     active when `app.feature-flags.provider=env` (or unset).
 *   - [UnleashFeatureFlagService] — talks to a self-hosted Unleash;
 *     active when `app.feature-flags.provider=unleash`.
 *
 * Flag-name convention: dot.separated.lower.kebab (`payments.enabled`,
 * `chaos.injector.enabled`). Matches Spring property style so the env
 * provider can map directly.
 */
interface FeatureFlagService {

    /**
     * Resolve a boolean flag.
     *
     * @param flag dot.separated identifier (e.g. `payments.enabled`).
     * @param default returned when the flag is unknown OR the provider
     *   is unreachable. Choose conservatively — for safety toggles,
     *   default `false`; for reversible UI flags, default `true`.
     */
    fun isEnabled(flag: String, default: Boolean = false): Boolean

    /**
     * Resolve a string flag (e.g. variant name, A/B bucket). Returns
     * `default` when the flag is unknown or the provider is degraded.
     */
    fun variant(flag: String, default: String = ""): String = default

    /**
     * Provider liveness — Grafana/health surfaces consult this when
     * deciding whether feature-flag answers are authoritative.
     */
    fun isReady(): Boolean = true
}
