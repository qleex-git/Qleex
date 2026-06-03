package com.qleex.auth.magiclink

import com.qleex.auth.AccountContext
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
 * Single-use magic-link token (V74). The raw 256-bit token lives only in the
 * email link; this row stores its SHA-256 hash. [accountContext] is bound at
 * request time from the trusted Host and is authoritative on verify. [consumedAt]
 * enforces single-use via an atomic check on consume.
 */
@Entity
@Table(name = "magic_link_tokens")
class MagicLinkToken(
    @Column(nullable = false)
    val identifier: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "account_context", nullable = false)
    val accountContext: AccountContext,

    @Column(name = "token_hash", nullable = false)
    val tokenHash: String,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "consumed_at")
    var consumedAt: Instant? = null,

    // No Instant.now() default — callers must pass a Clock-derived value (testable,
    // no wall-clock footgun). See RegistrationPendingToken for the same convention.
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "request_ip_prefix")
    val requestIpPrefix: String? = null,

    @Column(name = "request_user_agent_short")
    val requestUserAgentShort: String? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
