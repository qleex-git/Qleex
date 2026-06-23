package com.qleex.content

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Tier 2 #2 «AI-контент-студия». Default OFF — endpoints 404 until `app.content.enabled=true`.
 * Generation is template-based today (no AI), so the feature is rail-independent; flip it on whenever.
 */
@ConfigurationProperties(prefix = "app.content")
data class ContentProperties(
    val enabled: Boolean = false,
)
