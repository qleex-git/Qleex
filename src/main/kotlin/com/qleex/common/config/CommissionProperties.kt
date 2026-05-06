package com.qleex.common.config

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Commission and onboarding-promo tuning.
 *
 * promoDays — length of the per-master 0% promotion window granted at signup.
 * Default 90 (≈ 3 calendar months). Tuneable per environment without a DB
 * migration; existing masters are unaffected since the deadline is fixed at
 * profile creation time. Value is in calendar days.
 */
@Validated
@ConfigurationProperties(prefix = "app.commission")
data class CommissionProperties(
    @field:Min(1)
    val promoDays: Long = 90,
)
