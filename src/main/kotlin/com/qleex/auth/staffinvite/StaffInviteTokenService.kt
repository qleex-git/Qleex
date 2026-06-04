package com.qleex.auth.staffinvite

import com.qleex.users.enums.Role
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
 * Issues + consumes single-use staff-invite confirm-email tokens. 256-bit SecureRandom token
 * (raw token only ever in the email link), stored as SHA-256 hash. Single-use enforced atomically
 * on [consume] (pessimistic lock + consumedAt). All consume failures collapse to one generic
 * BadCredentialsException. Mirrors MagicLinkService.
 */
@Service
class StaffInviteTokenService(
    private val repository: StaffInviteTokenRepository,
    private val clock: Clock,
) {
    private val secureRandom = SecureRandom()

    data class IssuedInvite(val rawToken: String, val expiresAt: Instant)
    data class ConsumedInvite(val identifier: String, val targetRole: Role)

    @Transactional(isolation = Isolation.SERIALIZABLE, propagation = Propagation.REQUIRES_NEW)
    fun issue(email: String, targetRole: Role): IssuedInvite {
        val identifier = email.trim().lowercase()
        val now = Instant.now(clock)
        // Supersede any prior unconsumed invite for this email (reinvite semantics).
        repository.deleteByIdentifier(identifier)
        val rawToken = generateRawToken()
        val expiresAt = now.plusSeconds(TTL_SECONDS)
        repository.save(
            StaffInviteToken(
                identifier = identifier,
                targetRole = targetRole,
                tokenHash = hash(rawToken),
                expiresAt = expiresAt,
                createdAt = now,
            ),
        )
        return IssuedInvite(rawToken = rawToken, expiresAt = expiresAt)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun consume(rawToken: String): ConsumedInvite {
        val now = Instant.now(clock)
        val token = repository.findByTokenHashForUpdate(hash(rawToken)) ?: throw genericFailure()
        if (token.consumedAt != null || token.expiresAt.isBefore(now)) throw genericFailure()
        token.consumedAt = now
        repository.save(token)
        return ConsumedInvite(identifier = token.identifier, targetRole = token.targetRole)
    }

    /** Revoke any pending invite for an email (used when removing a not-yet-confirmed staff). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun revoke(email: String) {
        repository.deleteByIdentifier(email.trim().lowercase())
    }

    private fun genericFailure() = BadCredentialsException("Приглашение недействительно или истекло")

    private fun generateRawToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun hash(rawToken: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return Base64.getEncoder().encodeToString(digest.digest(rawToken.toByteArray(StandardCharsets.UTF_8)))
    }

    companion object {
        const val TTL_SECONDS = 86_400L // 24h
        private const val TOKEN_BYTES = 32
    }
}
