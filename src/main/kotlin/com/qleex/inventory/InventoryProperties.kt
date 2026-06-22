package com.qleex.inventory

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * #11 inventory feature flag. Default OFF — the whole surface (CRUD now, deduction in Инкр.2) stays
 * dark until the feature is complete and enabled per-env. Auto-registered via @ConfigurationPropertiesScan.
 */
@Validated
@ConfigurationProperties(prefix = "app.inventory")
data class InventoryProperties(
    val enabled: Boolean = false,
)
