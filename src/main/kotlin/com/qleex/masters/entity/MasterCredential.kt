package com.qleex.masters.entity

import com.qleex.masters.enums.MasterCredentialKind
import com.qleex.masters.enums.ModerationStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A master's trust document (diploma / certificate / license / award) shown on
 * the public profile. Mirrors [MasterPortfolioPhoto]'s owner/storage/visibility model,
 * with ONE deliberate difference: credentials do NOT run async image processing (see
 * [com.qleex.masters.MasterCredentialService.addCredential]) — the sync magic-bytes
 * check at attach time is the sole content-safety gate.
 */
@Entity
@Table(name = "master_credentials")
class MasterCredential(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(nullable = false)
    var title: String,

    @Column(nullable = false)
    val url: String,

    @Column(name = "storage_key")
    val storageKey: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var kind: MasterCredentialKind = MasterCredentialKind.CERTIFICATE,

    @Column
    var issuer: String? = null,

    @Column(name = "issued_year")
    var issuedYear: Int? = null,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    // Auto-approve on upload is DELIBERATE (no pre-publication human queue): content
    // safety is enforced synchronously at attach time by S3ImageMagicBytesValidator
    // (rejects polyglots/non-images). Unlike portfolio there is NO async handler, so a
    // credential is never flipped to REJECTED — moderationStatus is effectively always
    // APPROVED. PENDING/REJECTED are reserved for a future human-review queue; the read
    // paths already hide REJECTED so that queue can be added without a read-path change.
    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_status", nullable = false)
    var moderationStatus: ModerationStatus = ModerationStatus.APPROVED,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    // Bumped by MasterCredentialService on update/reorder (title/kind/issuer/order are
    // mutable in place) — created_at alone loses the edit history (V92).
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
