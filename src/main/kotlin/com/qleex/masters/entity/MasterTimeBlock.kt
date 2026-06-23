package com.qleex.masters.entity

import com.qleex.masters.enums.TimeBlockSource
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

@Entity
@Table(name = "master_time_blocks")
class MasterTimeBlock(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(name = "starts_at", nullable = false)
    val startsAt: Instant,

    @Column(name = "ends_at", nullable = false)
    val endsAt: Instant,

    @Column(name = "reason")
    val reason: String? = null,

    // T2.2 — MANUAL (in-app) vs EXTERNAL_SYNC (CalDAV pull). The sync only ever touches its own rows.
    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false)
    var source: TimeBlockSource = TimeBlockSource.MANUAL,

    // For EXTERNAL_SYNC rows: the source event's UID (idempotent upsert) + ETag (change detection).
    @Column(name = "external_uid")
    var externalUid: String? = null,

    @Column(name = "external_etag")
    var externalEtag: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
