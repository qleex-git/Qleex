package com.qleex.auth.registration

import com.qleex.auth.AccountContext
import com.qleex.users.enums.AuthProvider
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
 * Short-lived (≤10 min TTL) single-use token issued after a successful OTP
 * verify when the request did NOT bundle [com.qleex.auth.dto.RegistrationDataDto]
 * (two-stage registration flow, gated by `app.auth.split-consent.enabled`).
 *
 * The raw 32-byte URL-safe base64 token is returned to the client and stored
 * only as a SHA-256 hex digest in [tokenHash]. Single-use is enforced via the
 * compare-and-set update `SET consumed_at = now() WHERE id = ? AND consumed_at IS NULL`
 * in [RegistrationPendingTokenService.consume].
 *
 * Legal basis for persisting [providerUserId] before explicit ст.9 consent:
 * 152-ФЗ ст.6 ч.1 п.5 — pre-contractual measures at subject's initiative.
 * NO IP/UA stored here — collected only in post-consent audit rows.
 *
 * Retention: hard DELETE by [RegistrationPendingTokenCleanupScheduler] when
 * `expires_at < now() AND consumed_at IS NULL`.
 */
@Entity
@Table(name = "registration_pending_tokens")
class RegistrationPendingToken(

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    val tokenHash: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    val provider: AuthProvider,

    @Column(name = "provider_user_id", nullable = false, length = 254)
    val providerUserId: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "account_context", nullable = false, length = 16)
    val accountContext: AccountContext,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "consumed_at")
    var consumedAt: Instant? = null,

    // No default — `RegistrationPendingTokenService.issue` passes a clock-
    // derived `now` so test-clocks (Clock.fixed) determine the timestamp.
    // Auto-defaulting to `Instant.now()` (wall clock) would cause tests
    // asserting on `createdAt` or relative ages to flake.
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
