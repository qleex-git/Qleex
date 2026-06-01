package com.qleex.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * `app.client-config.*` — bootstrap config served to mobile/web clients at
 * `GET /api/v1/public/config`. Holds ONLY the minimum-supported-app-version
 * floors; feature flags and kill-switches are sourced live from their own beans
 * by [PublicConfigController], not duplicated here.
 *
 * Versions are **semver** `MAJOR.MINOR.PATCH`. The client compares its own build
 * version against these and shows a soft upgrade prompt (build `< soft`) or a hard
 * block (build `< hard`). The backend does NOT parse the client version — it only
 * publishes the floors.
 *
 * Version-floor changes are deploy-time (restart), which is acceptable: bumping a
 * minimum version is a deliberate release action, not an incident lever. The fast
 * incident lever is the per-feature kill-switch (see [PublicConfigController]).
 */
@Validated
@ConfigurationProperties(prefix = "app.client-config")
data class ClientConfigProperties(
    val minAppVersion: MinAppVersion = MinAppVersion(),
) {
    data class MinAppVersion(
        val soft: PlatformVersions = PlatformVersions(),
        val hard: PlatformVersions = PlatformVersions(),
    )

    data class PlatformVersions(
        val ios: String = "1.0.0",
        val android: String = "1.0.0",
    )
}
