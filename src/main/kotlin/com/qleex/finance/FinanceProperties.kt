package com.qleex.finance

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * #11 финмодуль feature flag (расходы + P&L). Default OFF — the surface stays dark per the gating
 * rule until enabled per-env. Separate from app.inventory.enabled and app.payments.enabled.
 * Auto-registered via @ConfigurationPropertiesScan.
 */
@Validated
@ConfigurationProperties(prefix = "app.finance.expenses")
data class FinanceProperties(
    val enabled: Boolean = false,
)
