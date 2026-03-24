package com.qleex.security

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.cors")
data class CorsProperties(
    val allowedOrigins: List<String> = listOf("http://localhost:3000"),
) {
    @PostConstruct
    fun validate() {
        require(allowedOrigins.isNotEmpty()) {
            "app.cors.allowed-origins must not be empty"
        }
        require(allowedOrigins.none { it == "*" }) {
            "app.cors.allowed-origins must not contain '*' (credentials=true is incompatible with wildcard)"
        }
        val activeProfiles = System.getProperty("spring.profiles.active") ?: ""
        if ("prod" in activeProfiles || "production" in activeProfiles) {
            require(allowedOrigins.none { it.contains("localhost") }) {
                "app.cors.allowed-origins contains localhost in production profile — likely misconfigured"
            }
        }
    }
}
