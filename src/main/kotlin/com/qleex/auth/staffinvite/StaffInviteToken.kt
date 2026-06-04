package com.qleex.auth.staffinvite

import com.qleex.users.enums.Role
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
 * Single-use staff-invite confirm-email token (V75). The raw 256-bit token lives only in the
 * emailed confirm link; this row stores its SHA-256 hash. [targetRole] (ADMIN/SUPPORT) is bound
 * at invite time. [consumedAt] enforces single-use atomically on consume. Mirrors MagicLinkToken.
 */
@Entity
@Table(name = "staff_invite_tokens")
class StaffInviteToken(
    @Column(nullable = false)
    val identifier: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "target_role", nullable = false)
    val targetRole: Role,

    @Column(name = "token_hash", nullable = false)
    val tokenHash: String,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "consumed_at")
    var consumedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
