package com.qleex.auth.otp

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

@Entity
@Table(name = "otp_codes")
class OtpCode(
    @Column(nullable = false)
    val identifier: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val type: OtpType,

    @Column(name = "code_hash", nullable = false)
    val codeHash: String,

    @Column(nullable = false)
    var attempts: Int = 0,

    @Column(name = "max_attempts", nullable = false)
    val maxAttempts: Int = 5,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "verified_at")
    var verifiedAt: Instant? = null,

    // No Instant.now() default — callers pass a Clock-derived value (testable).
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "fallback_sent", nullable = false)
    var fallbackSent: Boolean = false,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
