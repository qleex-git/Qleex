package com.qleex.finance.payroll

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * #11 финмодуль — Фаза 4 ЗП. Salon-staff payroll as **management accounting**: «сколько салон должен
 * мастеру» по завершённым записям. Payment-independent — does NOT register the master as ИП/самозанятый
 * and does NOT move money; the actual payout is a separate concern gated by `app.payments.enabled`.
 * Default OFF — the whole surface stays dark until enabled per-env.
 */
@Validated
@ConfigurationProperties(prefix = "app.finance.payroll")
data class PayrollProperties(
    val enabled: Boolean = false,
)
