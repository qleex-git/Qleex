package com.qleex.auth.mfa

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * One-time recovery code for a staff user (V76). Raw code (≥64-bit entropy) lives only in the
 * one-time display at generation; stored as SHA-256 hash. Single-use enforced by [usedAt]. A
 * recovery login forces re-enrollment + alerts.
 */
@Entity
@Table(name = "staff_recovery_codes")
class StaffRecoveryCode(
    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    @Column(name = "code_hash", nullable = false)
    val codeHash: String,

    @Column(name = "used_at")
    var usedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
