package com.qleex.auth.mfa

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * WebAuthn relying-party config. [rpId] is the registrable domain that covers BOTH staff hosts
 * (admin.* + support.*) — e.g. `qleex.com` in prod, `localhost` in dev. **rpId is immutable**:
 * changing it invalidates every registered passkey (mass re-enrollment). Pin it per environment.
 * [origins] is the exact set of allowed page origins (scheme+host+port) for both staff sub-sites.
 */
@ConfigurationProperties(prefix = "app.auth.staff.webauthn")
data class WebAuthnProperties(
    val rpId: String = "localhost",
    val rpName: String = "Qleex",
    val origins: List<String> = listOf("http://admin.localhost:3000", "http://support.localhost:3000"),
    /** Pre-auth/registration challenge TTL (seconds). */
    val challengeTtlSeconds: Long = 300,
)
