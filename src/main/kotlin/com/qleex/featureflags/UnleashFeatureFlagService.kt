package com.qleex.featureflags

import io.getunleash.DefaultUnleash
import io.getunleash.UnleashContext
import io.getunleash.util.UnleashConfig

/**
 * Unleash-backed flag lookup. Active when
 * `app.feature-flags.provider=unleash` AND
 * `app.feature-flags.unleash.url` is set.
 *
 * The Unleash SDK polls the server every 10s by default and caches
 * decisions in-process — so [isEnabled] is a memory hit, not a network
 * round-trip. Initial poll-and-warm happens on bean construction.
 *
 * Failure mode: if Unleash is unreachable, the SDK falls back to the
 * last-known cache. If there is no cache (cold start with dead
 * Unleash), it falls back to `default` we pass in.
 */
class UnleashFeatureFlagService(
    appName: String,
    instanceId: String,
    apiUrl: String,
    apiToken: String,
) : FeatureFlagService {

    private val unleash: DefaultUnleash = DefaultUnleash(
        UnleashConfig.builder()
            .appName(appName)
            .instanceId(instanceId)
            .unleashAPI(apiUrl)
            .apiKey(apiToken)
            .synchronousFetchOnInitialisation(false) // don't block startup; first checks use defaults
            .build()
    )

    override fun isEnabled(flag: String, default: Boolean): Boolean =
        unleash.isEnabled(flag, default)

    override fun variant(flag: String, default: String): String {
        val v = unleash.getVariant(flag, UnleashContext.builder().build())
        return if (v.isEnabled && v.name.isNotEmpty()) v.name else default
    }

    override fun isReady(): Boolean =
        // Unleash SDK doesn't expose a public ready flag; we treat it
        // as ready unless `more.toggleNames()` is empty AND non-default
        // checks would always return defaults — which the SDK already
        // does gracefully. This stays optimistic.
        true
}
