package com.qleex.auth.magiclink

import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64

/**
 * Issues and consumes single-use magic-link tokens.
 *
 * Security model: 256-bit SecureRandom token (raw token only ever in the email
 * link), stored as SHA-256 hash. Single-use is enforced atomically — [consume]
 * pessimistic-locks the row and the first caller to flip `consumedAt` wins;
 * concurrent verifies of the same token see it already consumed and fail.
 * All consume failures (unknown / expired / already-used) collapse to ONE
 * generic [BadCredentialsException] → a single 401 to the client, so token
 * state is never disclosed. The raw token is never logged.
 *
 * No pepper: unlike a 6-digit OTP, a 256-bit token is infeasible to rainbow-table,
 * so plain SHA-256 at rest is sufficient (same rationale as refresh-token hashing).
 */
@Service
class MagicLinkService(
    private val repository: MagicLinkTokenRepository,
    private val properties: MagicLinkProperties,
    private val clock: Clock,
) {
    private val secureRandom = SecureRandom()

    data class IssuedToken(val rawToken: String, val expiresAt: Instant)

    data class ConsumedToken(
        val identifier: String,
        val accountContext: AccountContext,
        /** Soft signal — requester IP-prefix or UA differs from issue time. Never blocks. */
        val deviceMismatch: Boolean,
    )

    // SERIALIZABLE + REQUIRES_NEW: the cooldown/rate-limit read-then-write must not
    // race two concurrent requests for the same identifier (same reasoning as
    // OtpCodeService.generate).
    @Transactional(isolation = Isolation.SERIALIZABLE, propagation = Propagation.REQUIRES_NEW)
    fun issue(
        email: String,
        accountContext: AccountContext,
        requestIpPrefix: String?,
        requestUserAgentShort: String?,
    ): IssuedToken {
        val identifier = email.trim().lowercase()
        val now = Instant.now(clock)

        val last = repository.findFirstByIdentifierOrderByCreatedAtDesc(identifier)
        if (last != null && last.createdAt.plusSeconds(properties.cooldownSeconds).isAfter(now)) {
            throw BusinessRuleException("Подождите перед повторным запросом ссылки", ErrorCode.OTP_COOLDOWN)
        }

        val since = now.minusSeconds(properties.requestLimitWindowSeconds)
        if (repository.countByIdentifierAndCreatedAtAfter(identifier, since) >= properties.requestLimit) {
            throw BusinessRuleException("Слишком много запросов ссылки", ErrorCode.OTP_RATE_LIMITED)
        }

        val rawToken = generateRawToken()
        val expiresAt = now.plusSeconds(properties.ttlSeconds)
        repository.save(
            MagicLinkToken(
                identifier = identifier,
                accountContext = accountContext,
                tokenHash = hash(rawToken),
                expiresAt = expiresAt,
                createdAt = now,
                requestIpPrefix = requestIpPrefix,
                requestUserAgentShort = requestUserAgentShort?.take(MAX_UA_LENGTH),
            ),
        )
        return IssuedToken(rawToken = rawToken, expiresAt = expiresAt)
    }

    // REQUIRES_NEW so the consume commits independently — same durability reasoning
    // as OtpCodeService.verify.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun consume(
        rawToken: String,
        requestIpPrefix: String?,
        requestUserAgentShort: String?,
    ): ConsumedToken {
        val now = Instant.now(clock)
        val token = repository.findByTokenHashForUpdate(hash(rawToken)) ?: throw genericFailure()
        if (token.consumedAt != null || token.expiresAt.isBefore(now)) {
            throw genericFailure()
        }
        token.consumedAt = now
        repository.save(token)

        // Both sides must be present to call it a mismatch — a missing consume-time
        // IP/UA (proxy stripped it, background fetch) is "no information", NOT a
        // mismatch, so we don't spam new-device alerts on every such verify.
        val ua = requestUserAgentShort?.take(MAX_UA_LENGTH)
        val mismatch =
            (token.requestIpPrefix != null && requestIpPrefix != null && token.requestIpPrefix != requestIpPrefix) ||
                (token.requestUserAgentShort != null && ua != null && token.requestUserAgentShort != ua)

        return ConsumedToken(
            identifier = token.identifier,
            accountContext = token.accountContext,
            deviceMismatch = mismatch,
        )
    }

    /**
     * Cleanup sweep — caller (scheduler) runs this regardless of the feature flag.
     * Deletes rows older than BOTH the rate-limit window and the cooldown so neither
     * gate's memory is ever eroded by cleanup (the cooldown gate reads the latest row
     * via findFirstByIdentifierOrderByCreatedAtDesc — purging it early would let a
     * user bypass the cooldown). maxOf guards the case where an operator sets
     * cooldownSeconds > requestLimitWindowSeconds. Expired-but-recent rows linger
     * harmlessly (consume rejects them). Keeps email-identifier (PII) retention tight.
     */
    @Transactional
    fun purgeStale(): Int {
        val retain = maxOf(properties.requestLimitWindowSeconds, properties.cooldownSeconds)
        val cutoff = Instant.now(clock).minusSeconds(retain)
        return repository.deleteCreatedBefore(cutoff)
    }

    /**
     * Cancel a token that was just issued (committed under REQUIRES_NEW) but whose
     * email failed to send — so the dead token doesn't burn the per-identifier
     * cooldown / request-window quota for a link the user never received. Called
     * cross-bean from AuthService, so this @Transactional is honoured by the proxy.
     */
    @Transactional
    fun deleteByRawToken(rawToken: String): Int = repository.deleteByTokenHash(hash(rawToken))

    // Single generic failure for unknown/expired/used → uniform 401, no state disclosure.
    private fun genericFailure() = BadCredentialsException("Ссылка устарела или недействительна")

    private fun generateRawToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun hash(rawToken: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return Base64.getEncoder().encodeToString(digest.digest(rawToken.toByteArray(StandardCharsets.UTF_8)))
    }

    private companion object {
        const val TOKEN_BYTES = 32 // 256-bit
        const val MAX_UA_LENGTH = 160
    }
}
