package com.qleex.featureflags

import org.springframework.core.env.Environment

/**
 * Default impl — flag values come from Spring [Environment] under
 * `app.feature-flags.<flag>`. The dot-separated flag name is
 * concatenated as-is, matching Spring's relaxed binding (kebab/snake/
 * camel all resolve to the same key).
 *
 * Example:
 *   isEnabled("payments.enabled", default=false)
 *     reads `app.feature-flags.payments.enabled` (or `APP_FEATURE_FLAGS_PAYMENTS_ENABLED`).
 *
 * Backwards-compat fallback: if the namespaced key is absent, the
 * adapter ALSO reads the legacy short form (`app.<flag>`) so callers
 * that switch from `@Value("\${app.payments.enabled}")` to this
 * service don't need a deploy-coordinated env-var rename.
 */
class EnvFeatureFlagService(
    private val env: Environment,
) : FeatureFlagService {

    override fun isEnabled(flag: String, default: Boolean): Boolean {
        val namespaced = "app.feature-flags.$flag"
        env.getProperty(namespaced, Boolean::class.java)?.let { return it }

        val legacy = "app.$flag"
        return env.getProperty(legacy, Boolean::class.java) ?: default
    }

    override fun variant(flag: String, default: String): String {
        val namespaced = "app.feature-flags.$flag"
        env.getProperty(namespaced)?.let { return it }

        val legacy = "app.$flag"
        return env.getProperty(legacy) ?: default
    }
}
