package com.qleex.consent

import com.qleex.consent.repository.ConsentAuditLogRepository
import com.qleex.retention.RetentionPolicy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * F80 — 152-ФЗ retention for `consent_audit_entries`.
 *
 * Each row carries `ip_address` and `user_agent` for forensic proof of the
 * consent decision. Unlike [com.qleex.audit.AuditService] (kept indefinitely
 * for forensic continuity per V25 design), consent-audit serves a narrower
 * purpose — proof a given decision was made — so 152-ФЗ proportionality
 * applies. Default window: 5 years (long end of GDPR analog windows).
 *
 * Override via `app.consent.retention.audit-days`.
 */
@Component
class ConsentAuditRetentionPolicy(
    private val repository: ConsentAuditLogRepository,
    @Value("\${app.consent.retention.audit-days:1825}") private val retentionDays: Long,
) : RetentionPolicy {

    override val name: String = "consent_audit_entries"

    override fun cleanup(now: Instant): Int =
        repository.deleteOlderThan(now.minus(retentionDays, ChronoUnit.DAYS))
}
