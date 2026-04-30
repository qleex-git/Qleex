package com.qleex.auth.otp

import com.qleex.retention.RetentionPolicy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * 152-ФЗ rationale: `otp_codes` carry phone/email identifier (PII).
 * Rate-limit window is 10 min; we keep records for the operator's
 * forensic-audit need (mass-OTP-abuse investigation) but no longer.
 *
 * Default: 7 days. Override via `app.auth.retention.otp-days`.
 */
@Component
class OtpCodeRetentionPolicy(
    private val cleanupService: OtpCodeCleanupService,
    @Value("\${app.auth.retention.otp-days:7}") private val retentionDays: Long,
) : RetentionPolicy {

    override val name: String = "otp_codes"

    override fun cleanup(now: Instant): Int =
        cleanupService.deleteCreatedBefore(now.minus(retentionDays, ChronoUnit.DAYS))
}
