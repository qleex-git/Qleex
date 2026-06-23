package com.qleex.calendarsync.entity

import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.PiiLocality
import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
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
 * T2.2 — a master's connection to an external calendar (Yandex 360 / Apple / Google / generic CalDAV).
 * The credential lives in [secretEncrypted] (AES-GCM via CalendarSyncEncryptionService) and the
 * [piiLocality] gate governs whether a push to this calendar may carry client PII (152-ФЗ).
 *
 * `masterId` is the MasterProfile id stored as a plain UUID (FK enforced at the DB) — this is a lean
 * sync-state row queried by master, not a graph node, so no @ManyToOne navigation is needed.
 */
@Entity
@Table(name = "calendar_sync_account")
class CalendarSyncAccount(
    @Column(name = "master_id", nullable = false)
    val masterId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val provider: CalendarProvider,

    @Enumerated(EnumType.STRING)
    @Column(name = "pii_locality", nullable = false)
    val piiLocality: PiiLocality,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var direction: SyncDirection,

    @Column(name = "secret_encrypted", nullable = false)
    var secretEncrypted: String,

    @Column(name = "caldav_url")
    var caldavUrl: String? = null,

    @Column(name = "username")
    var username: String? = null,

    @Column(name = "sync_token")
    var syncToken: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: SyncAccountStatus = SyncAccountStatus.ACTIVE,

    @Column(name = "last_synced_at")
    var lastSyncedAt: Instant? = null,

    @Column(name = "last_error")
    var lastError: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
