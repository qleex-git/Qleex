package com.qleex.auth.oauth

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties("app.auth.oauth")
data class OAuthProperties(
    val google: ProviderProperties = ProviderProperties(),
    val apple: ProviderProperties = ProviderProperties(),
) {
    data class ProviderProperties(
        val enabled: Boolean = false,
        val clientId: String = "",
        val jwksUri: String = "",
        val issuer: String = "",
    ) {
        init {
            // Fail fast at config-binding time instead of a confusing 401 on first login:
            // an enabled provider with blank client-id/jwks-uri can never verify a real
            // token (audience + JWKS checks reject everything).
            if (enabled) {
                require(clientId.isNotBlank()) { "app.auth.oauth provider enabled but client-id is blank" }
                require(jwksUri.isNotBlank()) { "app.auth.oauth provider enabled but jwks-uri is blank" }
            }
        }
    }
}
