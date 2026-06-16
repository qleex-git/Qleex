package com.qleex.users.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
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
 * One row = one logical session (one device / one browser).
 *
 * `sessionId` is encoded in the access-token's `sid` claim at issue-time and
 * stays stable across RT rotations (rotation swaps `tokenHash`, never `sessionId`).
 * The /me/sessions surface uses `sessionId` to match `isCurrent` for the request
 * actually serving the list — see [com.qleex.users.SessionsController].
 *
 * Metadata fields (`lastUsedAt`, `userAgentShort`, `ipPrefix`) are populated by
 * `SessionMetadataService` at refresh-rotation time only — NEVER on every
 * authenticated request (would write-amplify a hot table). 5-minute throttle.
 */
@Entity
@Table(name = "refresh_tokens")
class RefreshToken(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "token_hash", nullable = false, unique = true)
    val tokenHash: String,

    @Column(name = "device_id")
    val deviceId: String? = null,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    /** Stable per-session UUID — JWT `sid` claim mirrors this. V68. */
    @Column(name = "session_id", nullable = false, unique = true, updatable = false)
    val sessionId: UUID = UUID.randomUUID(),

    /** Throttled to ≤1 update per 5 min — see SessionMetadataService. V68. */
    @Column(name = "last_used_at")
    var lastUsedAt: Instant? = null,

    /** Truncated User-Agent (160 chars) for device-type icon parsing. V68. */
    @Column(name = "user_agent_short", length = 160)
    var userAgentShort: String? = null,

    /** /24 IPv4 or /48 IPv6 — never full IP. 152-ФЗ data-minimisation. V68. */
    @Column(name = "ip_prefix", length = 48)
    var ipPrefix: String? = null,

    /**
     * Surface the session was minted for (CLIENT/MASTER/ADMIN/SUPPORT) — the
     * refresh endpoint rejects a rotation whose request surface differs, so a
     * session can't migrate across subdomains. NULL = legacy row from before
     * surface-binding (V27): refreshable once, then stamped on rotation.
     */
    @Column(name = "surface", length = 16)
    var surface: String? = null,

    // No Instant.now() default — callers pass a Clock-derived value (testable).
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
