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
    )
}
