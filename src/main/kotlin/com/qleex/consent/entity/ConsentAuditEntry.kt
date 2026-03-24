package com.qleex.consent.entity

import com.qleex.consent.enums.ConsentAuditAction
import com.qleex.consent.enums.ConsentCategory
import com.qleex.consent.enums.ConsentDecision
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "consent_audit_log")
class ConsentAuditEntry(
    @Column(name = "device_id", nullable = false)
    val deviceId: String,

    @Column(name = "user_id")
    val userId: UUID? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val action: ConsentAuditAction,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val category: ConsentCategory,

    @Enumerated(EnumType.STRING)
    @Column(name = "old_decision")
    val oldDecision: ConsentDecision? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "new_decision", nullable = false)
    val newDecision: ConsentDecision,

    @Column(name = "consent_version", nullable = false)
    val consentVersion: Int,

    @Column(name = "ip_address")
    val ipAddress: String? = null,

    @Column(name = "user_agent")
    val userAgent: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
