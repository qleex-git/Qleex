package com.qleex.clientnotes.importing.entity

import com.qleex.clientnotes.importing.enums.ImportSource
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
 * T1.2 — one client-base import, the unit of one-shot revert. `createdCount` = stub Users created by
 * this import (for the revert report). `revertedAt` set once reverted (idempotent). master_id is a
 * plain UUID (no JPA relation) — this is append-only provenance, never lazily traversed.
 */
@Entity
@Table(name = "import_batch")
class ImportBatch(
    @Column(name = "master_id", nullable = false, updatable = false)
    val masterId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    val source: ImportSource,

    @Column(name = "created_count", nullable = false)
    var createdCount: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "reverted_at")
    var revertedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
