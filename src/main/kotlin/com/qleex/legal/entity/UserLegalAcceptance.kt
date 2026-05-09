package com.qleex.legal.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Immutable per-user acceptance of one legal document version.
 *
 * Append-only: we never DELETE rows. Withdrawal sets `withdrawnAt` so the
 * legal-evidence chain stays intact (the user accepted v2 on date X, then
 * withdrew on date Y — both are forensically retrievable).
 *
 * `documentVersion` is denormalised from [LegalDocument.version] at write
 * time. If a `LegalDocument` row is later edited (admin error, content
 * tweak that did not warrant a version bump), the recorded `documentVersion`
 * here stays exactly what the user agreed to.
 *
 * Audit fields (`ipAddress`, `userAgent`, `requestId`) implement
 * **Guardrail 2** of the legal-doc plan — every acceptance carries
 * forensic context.
 */
@Entity
@Table(name = "user_legal_acceptances")
class UserLegalAcceptance(
    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    @Column(name = "document_id", nullable = false)
    val documentId: UUID,

    @Column(name = "document_version", nullable = false)
    val documentVersion: Int,

    @Column(name = "accepted_at", nullable = false, updatable = false)
    val acceptedAt: Instant = Instant.now(),

    @Column(name = "ip_address")
    val ipAddress: String? = null,

    @Column(name = "user_agent", length = 512)
    val userAgent: String? = null,

    @Column(name = "request_id")
    val requestId: String? = null,

    @Column(name = "withdrawn_at")
    var withdrawnAt: Instant? = null,

    @Column(name = "withdrawal_reason", length = 500)
    var withdrawalReason: String? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
