package com.qleex.audit

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface AuditRepository : JpaRepository<AuditEvent, UUID> {

    fun findByActorIdOrderByCreatedAtDesc(actorId: UUID, pageable: Pageable): Page<AuditEvent>
}
