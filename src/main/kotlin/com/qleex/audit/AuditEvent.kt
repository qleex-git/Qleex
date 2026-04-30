package com.qleex.audit

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "audit_events")
class AuditEvent(
    @Column(name = "actor_id")
    val actorId: UUID? = null,

    @Column(nullable = false)
    val action: String,

    @Column(name = "entity_type")
    val entityType: String? = null,

    @Column(name = "entity_id")
    val entityId: String? = null,

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    val metadata: String? = null,

    @Column(name = "ip_address")
    val ipAddress: String? = null,

    @Column(name = "user_agent")
    val userAgent: String? = null,

    @Column
    val reason: String? = null,

    @Column(name = "request_id")
    val requestId: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    /**
     * Hash chain (W3.5). Заполняется trigger'ом `audit_events_hash_chain_fn` на INSERT.
     * Не передаётся из приложения (insertable=false). Используется AuditHashVerifier'ом (W3.6).
     */
    @Column(name = "prev_hash", insertable = false, updatable = false)
    val prevHash: String? = null,

    @Column(name = "current_hash", insertable = false, updatable = false)
    val currentHash: String? = null,

    /**
     * Monotonic strict-total-order sequence (V26). Replaces the
     * (created_at, id) tuple as the canonical chain ordering key.
     * Populated by IDENTITY ALWAYS at insert; never set by app code.
     */
    @Column(name = "seq_num", insertable = false, updatable = false)
    val seqNum: Long? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
