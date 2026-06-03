package com.qleex.auth.registration

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.users.enums.AuthProvider
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64

/**
 * Mints and consumes opaque single-use registration tokens that bridge the
 * OTP-verify step and the consent-completion step in the two-stage signup
 * flow (default + only signup path since 2026-05-23).
 *
 * Token shape: 32 random bytes from [SecureRandom] → URL-safe Base64 (43
 * chars, no padding). The raw token is returned to the client exactly once
 * in [issue] and stored only as a SHA-256 hex digest. Not a JWT — server-
 * side single-use enforcement + revocation-on-cleanup are first-class.
 *
 * Storage minimisation (152-ФЗ ст.6 ч.1 п.5 → ст.9 deferred): no IP, no UA,
 * no name/age/gender persisted here. Provider + normalised identifier only.
 *
 * Audit-chain integrity (V25): every [issue] / [consume] writes a hash-
 * chained audit row with **masked** identifier — format pinned by
 * [com.qleex.auth.AuthService.maskIdentifier] semantics, regression test
 * [MaskIdentifierFormatPinTest] locks the exact format.
 */
@Service
class RegistrationPendingTokenService(
    private val repository: RegistrationPendingTokenRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.auth.registration-pending.ttl-seconds:600}") private val ttlSeconds: Long = 600,
) {
    private val log = LoggerFactory.getLogger(RegistrationPendingTokenService::class.java)
    private val secureRandom = SecureRandom()

    /**
     * Mint a fresh pending token bound to (provider, providerUserId, accountContext).
     *
     * Runs in the **caller's transaction** (REQUIRED). This is intentional:
     * the verify-method opens a single transaction that covers
     * (a) OTP consume in `OtpCodeService.verify`,
     * (b) outcome computation in `findOrCreateUserOrPending`,
     * (c) `issue()` here,
     * (d) audit row write.
     * A failure at any step rolls all four back — no audit-chain hole, no
     * orphan pending row, no consumed-but-unaudited OTP.
     *
     * Lazy purge + invalidate-on-reissue: before insert we (1) hard-delete
     * any expired-unconsumed rows for the same identifier (defence-in-depth
     * against scheduler drift), then (2) mark any still-live unconsumed
     * rows as consumed (invalidate-on-reissue UX — supports user reloading
     * the tab and re-requesting an OTP without permanent lockout).
     */
    @Transactional(propagation = Propagation.REQUIRED)
    fun issue(
        provider: AuthProvider,
        providerUserId: String,
        accountContext: AccountContext,
    ): RegistrationOutcome.NewPending {
        val now = Instant.now(clock)

        // (1) Lazy purge expired-and-unconsumed for this identifier — defence
        //     in depth against scheduler drift.
        repository.deleteExpiredForIdentifier(provider, providerUserId, now)

        // (2) Invalidate any live unconsumed pending for this identifier so
        //     the UNIQUE partial index doesn't block insert. This is the
        //     invalidate-on-reissue semantic: user reloaded tab, re-requested
        //     OTP, old pending tombstoned, fresh one issued.
        val invalidated = repository.invalidateLiveForIdentifier(provider, providerUserId, now)

        // (3) Mint raw token + persist hash-only row.
        val rawToken = mintRawToken()
        val tokenHash = sha256Hex(rawToken)
        val expiresAt = now.plusSeconds(ttlSeconds)

        try {
            repository.save(
                RegistrationPendingToken(
                    tokenHash = tokenHash,
                    provider = provider,
                    providerUserId = providerUserId,
                    accountContext = accountContext,
                    expiresAt = expiresAt,
                    createdAt = now,
                ),
            )
        } catch (ex: org.springframework.dao.DataIntegrityViolationException) {
            // Two concurrent OTP-verify requests for the same brand-new
            // identifier can race past `invalidateLiveForIdentifier` (both
            // see 0 rows because neither has inserted yet) and both attempt
            // INSERT — the `uq_reg_pending_active_per_identifier` unique
            // partial index lets one win and the other hits this. Convert
            // to a retryable BusinessRuleException so the client gets a
            // clear "retry the OTP request" message instead of a generic
            // 500 with stack trace. Matches the pattern in
            // [com.qleex.auth.AuthService.findOrCreateUser].
            meterRegistry.counter("auth.registration.pending.concurrent_insert").increment()
            throw BusinessRuleException(
                "Параллельный запрос — повторите попытку",
                ErrorCode.CONCURRENT_MODIFICATION,
            )
        }

        // (4) Audit + metric.
        auditService.log(
            action = AuditActions.REGISTRATION_PENDING_ISSUED,
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "provider" to provider.name,
                    "accountContext" to accountContext.name,
                    "identifier" to maskIdentifier(providerUserId),
                    "expiresInSeconds" to ttlSeconds,
                    "invalidatedPriorPendings" to invalidated,
                ),
            ),
        )
        meterRegistry.counter("auth.registration.pending.issued", "provider", provider.name).increment()

        return RegistrationOutcome.NewPending(rawToken, ttlSeconds)
    }

    /**
     * Validate + consume a raw token. Throws
     * [BusinessRuleException(ErrorCode.REGISTRATION_PENDING_INVALID)] if
     * unknown/already-consumed; [ErrorCode.REGISTRATION_PENDING_EXPIRED]
     * if past `expires_at`.
     *
     * No 60-second replay window (see plan AD-6) — single-use is absolute,
     * idempotency for legitimate double-tap is solved client-side via
     * `consentSubmittingRef` + the unique partial index in the database.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    fun consume(rawToken: String): ValidatedPending {
        val now = Instant.now(clock)
        val tokenHash = sha256Hex(rawToken)

        val row = repository.findByTokenHashForUpdate(tokenHash)
        if (row == null) {
            meterRegistry.counter("auth.registration.pending.invalid", "reason", "unknown").increment()
            throw BusinessRuleException(
                "Регистрационный токен недействителен. Начните вход заново.",
                ErrorCode.REGISTRATION_PENDING_INVALID,
            )
        }

        if (row.consumedAt != null) {
            meterRegistry.counter("auth.registration.pending.invalid", "reason", "replay").increment()
            throw BusinessRuleException(
                "Регистрационный токен уже использован. Начните вход заново.",
                ErrorCode.REGISTRATION_PENDING_INVALID,
            )
        }

        if (row.expiresAt.isBefore(now)) {
            meterRegistry.counter("auth.registration.pending.invalid", "reason", "expired").increment()
            throw BusinessRuleException(
                "Время ожидания истекло. Начните вход заново.",
                ErrorCode.REGISTRATION_PENDING_EXPIRED,
            )
        }

        // Compare-and-set: another thread may consume concurrently; rowsAffected=0
        // means we lost the race and the request must be treated as a replay.
        val rowsAffected = repository.markConsumed(requireNotNull(row.id) { "persisted pending token must have a DB id" }, now)
        if (rowsAffected == 0) {
            meterRegistry.counter("auth.registration.pending.invalid", "reason", "race_lost").increment()
            throw BusinessRuleException(
                "Регистрационный токен уже использован. Начните вход заново.",
                ErrorCode.REGISTRATION_PENDING_INVALID,
            )
        }

        return ValidatedPending(
            provider = row.provider,
            providerUserId = row.providerUserId,
            accountContext = row.accountContext,
        )
    }

    private fun mintRawToken(): String {
        val bytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Delegate to the shared [com.qleex.auth.IdentifierMasker] so this and
     * `AuthService` produce byte-for-byte identical masked output — the V25
     * audit chain's tamper detector requires the two producers to agree, and
     * the prior duplicate implementations were a known footgun (the earlier
     * KDoc here explicitly flagged extraction as deferred). Both pinning
     * tests now exercise the same `IdentifierMasker.mask` code path.
     */
    internal fun maskIdentifier(id: String): String = com.qleex.auth.IdentifierMasker.mask(id)

    data class ValidatedPending(
        val provider: AuthProvider,
        val providerUserId: String,
        val accountContext: AccountContext,
    )
}
