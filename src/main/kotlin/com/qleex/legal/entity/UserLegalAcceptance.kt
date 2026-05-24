package com.qleex.legal.entity

import com.qleex.legal.enums.AcceptanceMode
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

    /**
     * V65 forensic field — how the user expressed acceptance for this
     * document. CLICK by default for back-compat with V39-V64 rows.
     * BROWSE is only legal for civil-law oferta acceptance (T&C); never
     * use BROWSE for ПДн consent or AGE_DECLARATION (152-ФЗ ст.9 ч.2
     * требует явный affirmative act).
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "acceptance_mode", nullable = false, length = 16)
    val acceptanceMode: AcceptanceMode = AcceptanceMode.CLICK,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
