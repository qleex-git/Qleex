package com.qleex.security

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.cors")
data class CorsProperties(
    val allowedOrigins: List<String> = listOf("http://localhost:3000"),
) {
    private lateinit var environment: Environment

    @org.springframework.beans.factory.annotation.Autowired
    fun setEnvironment(env: Environment) {
        this.environment = env
    }

    @PostConstruct
    fun validate() {
        require(allowedOrigins.isNotEmpty()) {
            "app.cors.allowed-origins must not be empty"
        }
        require(allowedOrigins.none { it == "*" }) {
            "app.cors.allowed-origins must not contain '*' (credentials=true is incompatible with wildcard)"
        }
        if (environment.acceptsProfiles(Profiles.of("prod", "production"))) {
            require(allowedOrigins.none { it.contains("localhost") }) {
                "app.cors.allowed-origins contains localhost in production profile — likely misconfigured"
            }
        }
    }
}
