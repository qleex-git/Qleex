package com.qleex.tax

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Tier 2 #6 «Налоговая копилка». Default OFF — the tax endpoints 404 and nothing is computed until
 * `app.tax.enabled=true`. The estimate is rail-independent (a displayed reserve, not custody), so this
 * can be flipped on ahead of the payments rail.
 */
@ConfigurationProperties(prefix = "app.tax")
data class TaxProperties(
    val enabled: Boolean = false,
)
