package com.qleex.auth.identity

import com.qleex.audit.AuditService
import com.qleex.auth.oauth.AppleOAuthService
import com.qleex.auth.oauth.GoogleOAuthService
import com.qleex.auth.oauth.OAuthProperties
import com.qleex.auth.oauth.OAuthProviderDisabledException
import com.qleex.bot.BotContext
import com.qleex.bot.TelegramBotProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.email.SuspiciousActivitySignals
import com.qleex.users.entity.TelegramLinkToken
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Stage 4 of plan `snazzy-swinging-river.md` — connected-accounts surface.
 * Lets an authenticated user attach/detach Google, Apple, Telegram identities
 * on their account.
 *
 * Endpoints (all gated by [IdentityManagementProperties.enabled] at the
 * controller via @ConditionalOnProperty):
 *
 *  - [listIdentities]         — read-only summary with canDisconnect flags
 *  - [connectGoogle] / [connectApple] — verify provider id_token + nonce,
 *                              create UserAuthIdentity(provider, sub, verified)
 *  - [requestTelegramLink]    — issue TelegramLinkToken + return deeplink;
 *                              actual identity creation happens when user opens TG
 *  - [confirmTelegramLink]    — called from bot handler after `/start link_<token>`
 *  - [disconnect]             — remove identity row with ≥1-remaining guard
 *
 * **Staff rejected on connect**: every connect-path calls [rejectIfStaff]
 * first. Defence in depth on top of `AuthService.generateTokens`
 * STAFF_BLOCKED_PROVIDERS gate (which prevents login via those providers
 * even if an identity slipped through here).
 *
 * **EMAIL/PHONE disconnect rejected** at the controller level — those have
 * dedicated change-flows (EmailManagementController / PhoneManagementController)
 * that carry their own verification semantics. Disconnecting them via
 * /me/identities/{provider} would orphan accounts in an unrecoverable state.
 *
 * **Race safety**: V1 unique constraint `(provider, provider_user_id, account_context)`
 * is the atomic backstop. SERIALIZABLE on the connect/disconnect writes.
 * DataIntegrityViolation → IDENTITY_ALREADY_BOUND. Concurrent disconnects
 * surface as CONCURRENT_MODIFICATION via GlobalExceptionHandler.
 *
 * **Audit + observability**:
 *  - IDENTITY_CONNECTED / IDENTITY_DISCONNECTED with masked sub
 *  - IDENTITY_CONNECT_REJECTED / IDENTITY_DISCONNECT_REJECTED with reason
 *  - SUSPICIOUS_IDENTITY_CONNECT_AFTER_PASSWORD / AFTER_DEVICE_CHANGE
 *  - SUSPICIOUS_IDENTITY_DISCONNECT_BURST (3-in-10min sliding window)
 *  - Counter identity.management.action{action, result}
 */
@Service
class IdentityManagementService(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val telegramLinkTokenRepository: TelegramLinkTokenRepository,
    private val auditService: AuditService,
    private val googleOAuthService: GoogleOAuthService,
    private val appleOAuthService: AppleOAuthService,
    private val oAuthProperties: OAuthProperties,
    private val managementProperties: IdentityManagementProperties,
    private val telegramBotProperties: TelegramBotProperties,
    private val connectNonceService: ConnectNonceService,
    private val suspiciousActivitySignals: SuspiciousActivitySignals? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val meterRegistry: MeterRegistry? = null,
) {
    private val log = LoggerFactory.getLogger(IdentityManagementService::class.java)
    private val rng = SecureRandom()

    // ── list ───────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    fun listIdentities(user: User): IdentityListResponseDto {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val identities = userAuthIdentityRepository.findAllByUserId(userId)
            .filter { it.verified }
            .sortedBy { it.createdAt } // primary = oldest first
        val verifiedCount = identities.size

        return IdentityListResponseDto(
            identities = identities.map { identity ->
                val (canDisconnect, reason) = computeDisconnectability(identity.provider, verifiedCount)
                IdentitySummaryDto(
                    provider = identity.provider,
                    maskedSubject = maskSubject(identity.provider, identity.providerUserId),
                    verifiedAt = identity.createdAt,
                    canDisconnect = canDisconnect,
                    cannotDisconnectReason = reason,
                )
            },
        )
    }

    // ── connect Google ─────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun connectGoogle(user: User, idToken: String, nonce: String): IdentitySummaryDto {
        rejectIfStaff(user, AuthProvider.GOOGLE)
        return doConnectOAuth(user, AuthProvider.GOOGLE, idToken, nonce)
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun connectApple(user: User, idToken: String, nonce: String): IdentitySummaryDto {
        rejectIfStaff(user, AuthProvider.APPLE)
        return doConnectOAuth(user, AuthProvider.APPLE, idToken, nonce)
    }

    private fun doConnectOAuth(
        user: User,
        provider: AuthProvider,
        idToken: String,
        nonce: String,
    ): IdentitySummaryDto = instrument("connect_${provider.name.lowercase()}") {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }

        // Provider-disabled check BEFORE consuming nonce — a disabled provider
        // can't have minted a valid id_token, so consuming the nonce would
        // burn a single-use marker for nothing.
        when (provider) {
            AuthProvider.GOOGLE -> if (!oAuthProperties.google.enabled) {
                throw OAuthProviderDisabledException("google")
            }
            AuthProvider.APPLE -> if (!oAuthProperties.apple.enabled) {
                throw OAuthProviderDisabledException("apple")
            }
            else -> error("doConnectOAuth called with non-OAuth provider $provider")
        }

        // Consume nonce. If absent/expired/Redis-down → reject (fail-CLOSED).
        if (!connectNonceService.consume(userId, nonce)) {
            throw BusinessRuleException(
                "Nonce missing or expired — request a new one",
                ErrorCode.IDENTITY_NONCE_INVALID,
            )
        }

        // Verify id_token with the nonce we just consumed. Provider-specific
        // verifier asserts iss/aud/azp/exp/sig + the nonce claim. BadCredentials
        // propagates as 401 to the FE.
        val claims = when (provider) {
            AuthProvider.GOOGLE -> googleOAuthService.verifyIdToken(idToken, nonce)
            AuthProvider.APPLE -> appleOAuthService.verifyIdToken(idToken, nonce)
            else -> error("unreachable")
        }
        val sub = claims.subject ?: throw BadCredentialsException("Authentication failed")

        // User already has this provider linked? Idempotent surface — surface as
        // ALREADY_CONNECTED so FE can show "already connected" not "error".
        val existingForProvider = userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == provider }
        if (existingForProvider != null) {
            if (existingForProvider.providerUserId == sub) {
                // Same sub already connected — idempotent return.
                return@instrument toSummary(existingForProvider)
            }
            // Different sub for same provider on same user — reject (each
            // user has at most one identity per provider per account-context).
            throw BusinessRuleException(
                "У вас уже подключён аккаунт $provider",
                ErrorCode.IDENTITY_ALREADY_CONNECTED,
            )
        }

        // Sub bound to another user? Pre-check + DataIntegrityViolation backstop.
        val takenByOther = userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            provider, sub, user.accountContext,
        )
        if (takenByOther != null && takenByOther.user.id != userId) {
            throw BusinessRuleException(
                "Этот аккаунт уже привязан к другому пользователю",
                ErrorCode.IDENTITY_ALREADY_BOUND,
            )
        }

        // Suspicious-pattern detectors BEFORE the write commits so the audit
        // row + counter land at or before identity creation. Non-blocking.
        detectSuspiciousConnectAfterPassword(user, provider)
        detectSuspiciousConnectAfterDeviceChange(user, provider)

        val saved = try {
            // Stage 4 review K-M1 — `saveAndFlush` forces Hibernate to issue
            // the INSERT immediately (not at tx commit), so the
            // DataIntegrityViolationException for the unique-constraint race
            // surfaces INSIDE this try-catch. Without explicit flush, the
            // exception lands at commit time AFTER this try-catch, propagating
            // as 500 instead of being translated to IDENTITY_ALREADY_BOUND.
            userAuthIdentityRepository.saveAndFlush(
                UserAuthIdentity(
                    user = user,
                    provider = provider,
                    providerUserId = sub,
                    verified = true,
                    accountContext = user.accountContext,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // Race with parallel connect (uq_identity_provider_userid_context).
            throw BusinessRuleException(
                "Этот аккаунт уже привязан к другому пользователю",
                ErrorCode.IDENTITY_ALREADY_BOUND,
            )
        }

        auditService.log(
            action = "IDENTITY_CONNECTED",
            actorId = user.id,
            entityType = "IDENTITY",
            entityId = "${provider.name}:${maskSubject(provider, sub)}",
        )

        toSummary(saved)
    }

    // ── connect Telegram ───────────────────────────────────────────────────────

    /**
     * Issue (or reuse) a TelegramLinkToken for the user. FE composes the
     * deeplink + opens TG; the bot's `/start link_<token>` handler calls
     * [confirmTelegramLink] to create the actual `UserAuthIdentity(TELEGRAM)`.
     *
     * **Idempotent**: if an unused, non-expired token exists for this user
     * we return its details (don't issue a new one). Avoids accumulating
     * dead rows on rapid re-click.
     */
    // Stage 4 review K-M4 / S-M3 — SERIALIZABLE to close the race where two
    // concurrent /connect/telegram calls both find no existing token and
    // both save a new one. Predicate locks on the findFirstByUserId... read
    // serialise the two transactions; the second aborts with
    // CannotSerializeTransactionException → CONCURRENT_MODIFICATION envelope.
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun requestTelegramLink(user: User, context: BotContext): TelegramConnectIntentDto = instrument("connect_telegram") {
        rejectIfStaff(user, AuthProvider.TELEGRAM)
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val now = clock.instant()
        val ttl = Duration.ofSeconds(managementProperties.telegramLinkTtlSeconds)

        // Already has TG identity? Idempotent — surface as ALREADY_CONNECTED.
        val existing = userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.TELEGRAM }
        if (existing != null) {
            throw BusinessRuleException(
                "Telegram уже подключён",
                ErrorCode.IDENTITY_ALREADY_CONNECTED,
            )
        }

        // Reuse an existing unconsumed token within TTL if present.
        val existingToken = telegramLinkTokenRepository.findFirstByUserIdAndUsedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(userId, now)
        val (token, expiresAt) = if (existingToken != null) {
            existingToken.token to existingToken.expiresAt
        } else {
            val raw = randomTokenString()
            val saved = telegramLinkTokenRepository.save(
                TelegramLinkToken(
                    user = user,
                    token = raw,
                    expiresAt = now.plus(ttl),
                    botContext = context,
                    createdAt = now,
                ),
            )
            saved.token to saved.expiresAt
        }

        val botUsername = telegramBotProperties.configFor(context).username
        if (botUsername.isBlank()) {
            // Boot warning would have fired; here we hard-fail because the
            // deeplink would be unusable.
            throw IllegalStateException("Telegram bot username not configured for context $context")
        }

        auditService.log(
            action = "IDENTITY_TELEGRAM_LINK_ISSUED",
            actorId = user.id,
            entityType = "IDENTITY",
            metadata = """{"ttlSec":${managementProperties.telegramLinkTtlSeconds},"reused":${existingToken != null}}""",
        )

        TelegramConnectIntentDto(
            linkToken = token,
            deepLink = "https://t.me/$botUsername?start=link_$token",
            expiresInSeconds = Duration.between(now, expiresAt).seconds,
        )
    }

    /**
     * Called from [com.qleex.bot.TelegramUpdateHandler.handleLinkToken] after
     * the bot consumes the link token. Creates the verified TELEGRAM
     * identity. Idempotent if called twice for the same user+sub.
     *
     * Returns true if a NEW identity was created, false if already linked
     * (so caller doesn't send "Telegram привязан" twice).
     */
    @Transactional
    fun confirmTelegramLink(user: User, telegramUserId: Long): Boolean {
        // No rejectIfStaff here — the bot handler runs out-of-band; if a
        // legacy staff account already linked TG before Stage 4 it stays
        // linked (read-only). The connect-side guard in [requestTelegramLink]
        // is the gate that prevents NEW staff-TG attachments.

        val userId = requireNotNull(user.id) { "Bot-handler user must have id" }
        val subString = telegramUserId.toString()

        // Already linked (any provider+sub already bound to this user)?
        val existingForProvider = userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.TELEGRAM }
        if (existingForProvider != null) {
            if (existingForProvider.providerUserId == subString) {
                return false // idempotent — no-op
            }
            // User somehow has TG linked under a different ID. Audit + skip.
            auditService.log(
                action = "IDENTITY_CONNECT_REJECTED",
                actorId = user.id,
                entityType = "IDENTITY",
                entityId = "TELEGRAM:${OAuthSubjectMasker.mask(AuthProvider.TELEGRAM, subString)}",
                metadata = """{"reason":"already_connected_different_sub"}""",
            )
            return false
        }

        // Sub bound to another user?
        val takenByOther = userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.TELEGRAM, subString, user.accountContext,
        )
        if (takenByOther != null && takenByOther.user.id != userId) {
            auditService.log(
                action = "IDENTITY_CONNECT_REJECTED",
                actorId = user.id,
                entityType = "IDENTITY",
                entityId = "TELEGRAM:${OAuthSubjectMasker.mask(AuthProvider.TELEGRAM, subString)}",
                metadata = """{"reason":"already_bound"}""",
            )
            return false
        }

        try {
            // K-M1: saveAndFlush — same reasoning as doConnectOAuth above.
            userAuthIdentityRepository.saveAndFlush(
                UserAuthIdentity(
                    user = user,
                    provider = AuthProvider.TELEGRAM,
                    providerUserId = subString,
                    verified = true,
                    accountContext = user.accountContext,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // Race — another path linked it first.
            return false
        }

        auditService.log(
            action = "IDENTITY_CONNECTED",
            actorId = user.id,
            entityType = "IDENTITY",
            entityId = "TELEGRAM:${OAuthSubjectMasker.mask(AuthProvider.TELEGRAM, subString)}",
        )
        meterRegistry?.counter("identity.management.action", "action", "connect_telegram", "result", "success")?.increment()
        return true
    }

    // ── disconnect ─────────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun disconnect(user: User, provider: AuthProvider): Unit = instrument("disconnect_${provider.name.lowercase()}") {
        // EMAIL/PHONE rejected — use dedicated change-flow.
        if (provider == AuthProvider.EMAIL || provider == AuthProvider.PHONE) {
            auditService.log(
                action = "IDENTITY_DISCONNECT_REJECTED",
                actorId = user.id,
                entityType = "IDENTITY",
                metadata = """{"reason":"use_dedicated_surface","provider":"${provider.name}"}""",
            )
            throw BusinessRuleException(
                "Используйте смену email или телефона для этого действия",
                ErrorCode.IDENTITY_USE_DEDICATED_SURFACE,
            )
        }

        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val allIdentities = userAuthIdentityRepository.findAllByUserId(userId).filter { it.verified }
        val target = allIdentities.firstOrNull { it.provider == provider }
            ?: throw BusinessRuleException(
                "Этот способ входа не подключён",
                ErrorCode.IDENTITY_NOT_FOUND,
            )

        // ≥1 remaining check — would removing target leave 0?
        if (allIdentities.size <= 1) {
            auditService.log(
                action = "IDENTITY_DISCONNECT_REJECTED",
                actorId = user.id,
                entityType = "IDENTITY",
                entityId = "${provider.name}:${maskSubject(provider, target.providerUserId)}",
                metadata = """{"reason":"last_remaining"}""",
            )
            throw BusinessRuleException(
                "Нельзя удалить последний способ входа",
                ErrorCode.IDENTITY_LAST_REMAINING,
            )
        }

        userAuthIdentityRepository.delete(target)

        // Burst detection — non-blocking. Best-effort; failures are logged
        // inside SuspiciousActivitySignals and don't affect the disconnect.
        val windowMs = Duration.ofMinutes(managementProperties.disconnectBurstWindowMinutes).toMillis()
        suspiciousActivitySignals?.markIdentityDisconnect(userId, windowMs)
        val burstCount = suspiciousActivitySignals?.disconnectBurstCount(userId, windowMs) ?: 0L
        // Stage 4 review K-H2 — fire SUSPICIOUS audit EXACTLY ONCE per burst
        // window crossing, not on every subsequent disconnect past threshold.
        // tryMarkBurstAlertFired returns true the first time the marker is
        // set within the window (SETNX semantics + TTL = remaining window);
        // returns false on subsequent calls until the TTL expires.
        if (burstCount >= managementProperties.disconnectBurstThreshold &&
            suspiciousActivitySignals?.tryMarkBurstAlertFired(userId, windowMs) == true) {
            auditService.log(
                action = "SUSPICIOUS_IDENTITY_DISCONNECT_BURST",
                actorId = userId,
                entityType = "IDENTITY",
                metadata = """{"count":$burstCount,"windowMin":${managementProperties.disconnectBurstWindowMinutes}}""",
            )
            meterRegistry?.counter("identity.suspicious_pattern", "pattern", "disconnect_burst")?.increment()
        }

        auditService.log(
            action = "IDENTITY_DISCONNECTED",
            actorId = user.id,
            entityType = "IDENTITY",
            entityId = "${provider.name}:${maskSubject(provider, target.providerUserId)}",
        )
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun computeDisconnectability(provider: AuthProvider, verifiedCount: Int): Pair<Boolean, String?> = when {
        provider == AuthProvider.EMAIL || provider == AuthProvider.PHONE ->
            false to "USE_DEDICATED_SURFACE"
        verifiedCount <= 1 -> false to "LAST_REMAINING"
        else -> true to null
    }

    private fun toSummary(identity: UserAuthIdentity): IdentitySummaryDto {
        // Single-row summary — canDisconnect requires the full-list count
        // which we don't have here. Caller (connect handlers) pass through
        // canDisconnect=true since the new row guarantees at least 2
        // verified identities (the existing one + the new one).
        return IdentitySummaryDto(
            provider = identity.provider,
            maskedSubject = maskSubject(identity.provider, identity.providerUserId),
            verifiedAt = identity.createdAt,
            canDisconnect = true,
            cannotDisconnectReason = null,
        )
    }

    private fun maskSubject(provider: AuthProvider, sub: String): String =
        OAuthSubjectMasker.mask(provider, sub)

    private fun rejectIfStaff(user: User, provider: AuthProvider) {
        if (user.role.isStaff) {
            auditService.log(
                action = "STAFF_IDENTITY_CONNECT_BLOCKED",
                actorId = user.id,
                entityType = "IDENTITY",
                metadata = """{"role":"${user.role.name}","provider":"${provider.name}"}""",
            )
            meterRegistry?.counter(
                "identity.management.staff_blocked",
                "role", user.role.name,
                "provider", provider.name,
            )?.increment()
            throw BusinessRuleException(
                "Identity management disabled for this account",
                ErrorCode.IDENTITY_STAFF_BLOCKED,
            )
        }
    }

    // ── suspicious-pattern detectors (mirror PhoneManagementService) ───────────

    private fun detectSuspiciousConnectAfterPassword(user: User, provider: AuthProvider) {
        val passwordChangedAt = user.passwordChangedAt ?: return
        val since = Duration.between(passwordChangedAt, clock.instant())
        if (since.isNegative || since > SUSPICIOUS_AFTER_PASSWORD_WINDOW) return
        auditService.log(
            action = "SUSPICIOUS_IDENTITY_CONNECT_AFTER_PASSWORD",
            actorId = user.id,
            entityType = "IDENTITY",
            metadata = """{"provider":"${provider.name}","millisSincePasswordChange":${since.toMillis()}}""",
        )
        meterRegistry?.counter(
            "identity.suspicious_pattern",
            "pattern", "identity_connect_after_password",
        )?.increment()
    }

    private fun detectSuspiciousConnectAfterDeviceChange(user: User, provider: AuthProvider) {
        val userId = user.id ?: return
        val signals = suspiciousActivitySignals ?: return
        val lastDeviceChange = signals.lastNewDeviceLoginAt(userId) ?: return
        val since = Duration.between(lastDeviceChange, clock.instant())
        if (since.isNegative || since > SUSPICIOUS_AFTER_DEVICE_WINDOW) return
        auditService.log(
            action = "SUSPICIOUS_IDENTITY_CONNECT_AFTER_DEVICE_CHANGE",
            actorId = userId,
            entityType = "IDENTITY",
            metadata = """{"provider":"${provider.name}","millisSinceDeviceChange":${since.toMillis()}}""",
        )
        meterRegistry?.counter(
            "identity.suspicious_pattern",
            "pattern", "identity_connect_after_device_change",
        )?.increment()
    }

    // ── observability ──────────────────────────────────────────────────────────

    private inline fun <T> instrument(action: String, block: () -> T): T {
        return try {
            val r = block()
            meterRegistry?.counter("identity.management.action", "action", action, "result", "success")?.increment()
            r
        } catch (e: OAuthProviderDisabledException) {
            // Stage 4 review K-M2 — distinct `disabled` tag (was `rejected`).
            // Provider-disabled is a config gate, not a user-input rejection;
            // mixing it into `rejected` polluted alert thresholds.
            meterRegistry?.counter("identity.management.action", "action", action, "result", "disabled")?.increment()
            throw e
        } catch (e: BusinessRuleException) {
            meterRegistry?.counter("identity.management.action", "action", action, "result", "rejected")?.increment()
            throw e
        } catch (e: BadCredentialsException) {
            // Bad id_token signature / sub-missing / nonce-mismatch — count as
            // tampered (distinguishes from rejected user-input errors).
            meterRegistry?.counter("identity.management.action", "action", action, "result", "tampered")?.increment()
            throw e
        } catch (e: Exception) {
            meterRegistry?.counter("identity.management.action", "action", action, "result", "error")?.increment()
            throw e
        }
    }

    private fun randomTokenString(): String {
        val b = ByteArray(TOKEN_BYTES)
        rng.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private companion object {
        const val TOKEN_BYTES = 24
        val SUSPICIOUS_AFTER_PASSWORD_WINDOW: Duration = Duration.ofMinutes(5)
        val SUSPICIOUS_AFTER_DEVICE_WINDOW: Duration = Duration.ofMinutes(10)
    }
}
