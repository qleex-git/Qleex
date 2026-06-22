package com.qleex.deposit

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Feature #1 «Депозит по риску» — deterministic (no-LLM, RU-immune) client-reliability deposit policy.
 *
 * Default OFF. This flag gates whether the DECISION is computed + surfaced — and the master-facing CRM
 * reliability signal is valuable even with payments off (strategy §6 Track A: felt ROI before the rail).
 * The actual CHARGE is gated INDEPENDENTLY by `app.payments.enabled`; this property only decides the
 * deposit %, it never moves money.
 *
 * Thresholds are deliberately conservative (strategy §3 — graduated, not a blanket prepayment toggle):
 * a proven regular pays nothing; only genuinely risky or cold-start clients see a deposit.
 * Auto-registered via @ConfigurationPropertiesScan.
 */
@Validated
@ConfigurationProperties(prefix = "app.deposit.risk")
data class DepositRiskProperties(
    val enabled: Boolean = false,
    @field:Min(0) @field:Max(100) val baseDepositPercent: Int = 20, // MEDIUM tier
    @field:Min(0) @field:Max(100) val highDepositPercent: Int = 50, // HIGH tier
    // Cold-start (new-to-master) deposit. Default 0 = SIGNAL ONLY: the MEDIUM CRM badge shows, but
    // recommendedDepositPercent=0 → depositPercentSnapshot=0, so NO money moves even once payments are
    // live. Set >0 (e.g. 10) when the rail is on to actually insure against unknown strangers.
    @field:Min(0) @field:Max(100) val newToMasterDepositPercent: Int = 0,
    @field:Min(1) val noShowWindowDays: Long = 365,
    @field:Min(1) val lateCancelWindowDays: Long = 90,
    // Counts come from Long DB COUNTs — keep thresholds Long so every comparison is uniform Long >= Long.
    @field:Min(1) val highRiskNoShowThreshold: Long = 2,
    @field:Min(1) val highRiskLateCancelThreshold: Long = 3,
    @field:Min(1) val trustedRegularThreshold: Long = 3,
)
