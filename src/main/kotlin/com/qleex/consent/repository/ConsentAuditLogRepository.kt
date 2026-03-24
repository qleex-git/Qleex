package com.qleex.consent.repository

import com.qleex.consent.entity.ConsentAuditEntry
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ConsentAuditLogRepository : JpaRepository<ConsentAuditEntry, UUID>
