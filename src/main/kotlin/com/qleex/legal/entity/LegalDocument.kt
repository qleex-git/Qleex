package com.qleex.legal.entity

import com.qleex.legal.enums.LegalDocumentType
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
 * One published version of one legal document.
 *
 * Bumping a document's binding text = INSERT new row with `version+1` +
 * UPDATE the previous row's `deprecated_at`. This triggers re-acceptance
 * prompts (Sprint 4 modal) for users whose latest accepted version is now
 * < the current version.
 *
 * `contentHash` is sha256 of the rendered text — gives a client a way to
 * detect post-acceptance edits ("you accepted v2 of TERMS but the text at
 * /legal/terms now hashes differently"). Out-of-scope for MVP enforcement.
 */
@Entity
@Table(name = "legal_documents")
class LegalDocument(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val type: LegalDocumentType,

    @Column(nullable = false)
    val version: Int,

    @Column(nullable = false)
    val locale: String = "ru",

    @Column(name = "effective_at", nullable = false)
    val effectiveAt: Instant,

    @Column(name = "content_hash", nullable = false)
    val contentHash: String,

    @Column(name = "content_url", nullable = false)
    val contentUrl: String,

    @Column(name = "deprecated_at")
    var deprecatedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
