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
 * T1.2 — a historical visit for an imported / manually-recorded client. Append-only; NOT a booking
 * (so it can overlap real bookings without the GIST). Feeds `client_visit_unified` → the CRM
 * visits/spend/last-visit aggregates. `clientId` is `var` because ClientMergeService repoints it
 * (stub→survivor). IDs are plain UUIDs (no JPA relations) — history is never lazily traversed.
 */
@Entity
@Table(name = "imported_visit")
class ImportedVisit(
    @Column(name = "master_id", nullable = false, updatable = false)
    val masterId: UUID,

    @Column(name = "client_id", nullable = false)
    var clientId: UUID,

    @Column(name = "service_name", nullable = false, updatable = false)
    val serviceName: String,

    @Column(name = "starts_at", nullable = false, updatable = false)
    val startsAt: Instant,

    @Column(name = "price_kopecks", nullable = false, updatable = false)
    val priceKopecks: Long = 0,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    val source: ImportSource,

    @Column(name = "import_batch_id", updatable = false)
    val importBatchId: UUID? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
