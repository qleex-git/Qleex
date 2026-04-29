package com.qleex.featureflags

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

/**
 * Wires exactly one [FeatureFlagService] bean based on
 * `app.feature-flags.provider`:
 *   - `env` (default) → [EnvFeatureFlagService]
 *   - `unleash`        → [UnleashFeatureFlagService]
 *
 * Any other value falls back to `env` with a warning, so a typo in
 * config doesn't take the application down.
 */
@Configuration
class FeatureFlagsConfig {

    @Bean
    fun featureFlagService(
        @Value("\${app.feature-flags.provider:env}") provider: String,
        @Value("\${app.feature-flags.unleash.app-name:qleex-backend}") appName: String,
        @Value("\${app.feature-flags.unleash.instance-id:default}") instanceId: String,
        @Value("\${app.feature-flags.unleash.url:}") apiUrl: String,
        @Value("\${app.feature-flags.unleash.token:}") apiToken: String,
        env: Environment,
    ): FeatureFlagService = when {
        provider == "unleash" && apiUrl.isNotBlank() ->
            UnleashFeatureFlagService(appName, instanceId, apiUrl, apiToken)

        else -> EnvFeatureFlagService(env)
    }
}
