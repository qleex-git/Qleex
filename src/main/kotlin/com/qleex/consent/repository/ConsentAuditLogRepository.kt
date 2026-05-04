package com.qleex.consent.repository

import com.qleex.consent.entity.ConsentAuditEntry
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface ConsentAuditLogRepository : JpaRepository<ConsentAuditEntry, UUID> {

    /**
     * F80: bulk-delete consent_audit_entries older than [cutoff]. Required to
     * bound retention of `ip_address` and `user_agent` (personal data under
     * 152-ФЗ Roskomnadzor guidance). The proportionality requirement of 152-ФЗ
     * limits how long consent-decision proof must be kept; the default policy
     * (5 years) leaves it at the long end of GDPR analog windows.
     */
    @Modifying
    @Transactional
    @Query("DELETE FROM ConsentAuditEntry e WHERE e.createdAt < :cutoff")
    fun deleteOlderThan(@Param("cutoff") cutoff: Instant): Int
}
