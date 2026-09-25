package com.qleex.auth.otp

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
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
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Service
class OtpCodeService(
    private val otpCodeRepository: OtpCodeRepository,
    private val clock: Clock,
    private val environment: Environment,
    @Value("\${app.auth.otp.code-length}") private val codeLength: Int,
    @Value("\${app.auth.otp.ttl-seconds}") private val ttlSeconds: Long,
    @Value("\${app.auth.otp.max-attempts}") private val maxAttempts: Int,
    @Value("\${app.auth.otp.request-limit}") private val requestLimit: Long,
    @Value("\${app.auth.otp.request-limit-window-seconds}") private val requestLimitWindowSeconds: Long,
    @Value("\${app.auth.otp.cooldown-seconds:60}") private val cooldownSeconds: Long = 60,
    @Value("\${app.auth.otp.fixed-code:}") private val fixedCode: String = "",
    @Value("\${app.auth.otp.test-phone-pattern:\\+7999000\\d{4}}") private val testPhonePattern: String = "\\+7999000\\d{4}",
    @Value("\${app.auth.otp.test-email-pattern:test\\+.*@qleex\\.local}") private val testEmailPattern: String = "test\\+.*@qleex\\.local",
    @Value("\${app.auth.otp.pepper:}") private val pepper: String = "",
) {
    private val log = LoggerFactory.getLogger(OtpCodeService::class.java)
    private val secureRandom = SecureRandom()
    private lateinit var testPhoneRegex: Regex
    private lateinit var testEmailRegex: Regex

    @PostConstruct
    fun init() {
        testPhoneRegex = Regex(testPhonePattern)
        testEmailRegex = Regex(testEmailPattern)

        // Fail fast on misconfig: generateRandomCode() does Math.pow(10, codeLength).toInt(),
        // which silently overflows to Int.MAX_VALUE at codeLength >= 10 and then makes
        // secureRandom.nextInt(bound<=0) throw at first use. Bound it at boot instead.
        require(codeLength in OTP_CODE_MIN_LENGTH..OTP_CODE_MAX_LENGTH) {
            "app.auth.otp.code-length=$codeLength is out of the supported [$OTP_CODE_MIN_LENGTH,$OTP_CODE_MAX_LENGTH] range"
        }

        if (fixedCode.isNotBlank()) {
            val profiles = environment.activeProfiles.toSet()
            if ("e2e" !in profiles && "test" !in profiles && "local" !in profiles) {
                throw IllegalStateException(
                    "app.auth.otp.fixed-code is set but active profiles $profiles do not include 'e2e' or 'test'. " +
                        "Fixed OTP codes are only allowed in e2e/test profiles to prevent security risks in production."
                )
            }
            log.warn("[E2E] Fixed OTP code enabled for test identifiers only (profiles: {})", profiles)
        }

        val insecureProfiles = setOf("e2e", "test", "local")
        val activeProfiles = environment.activeProfiles.toSet()
        if (requestLimit > 100 && activeProfiles.none { it in insecureProfiles }) {
            throw IllegalStateException(
                "app.auth.otp.request-limit=$requestLimit is unreasonably high for profiles $activeProfiles. " +
                    "Values above 100 are only allowed in e2e/test/local profiles."
            )
        }

        // Pepper is required outside dev/test/e2e — prevents rainbow-table attacks on the otp_codes table
        // and ensures identical codes for different identifiers produce distinct hashes.
        if (pepper.isBlank() && activeProfiles.none { it in insecureProfiles }) {
            throw IllegalStateException(
                "app.auth.otp.pepper is required in profiles $activeProfiles. " +
                    "Set OTP_PEPPER env var to a random secret (min 32 bytes base64)."
            )
        }
        if (pepper.isBlank()) {
            log.warn("[OTP] pepper is empty — using SHA-256 fallback (insecure, dev/test only)")
        }
    }

    // REQUIRES_NEW: without it, Spring's JpaTransactionManager silently ignores
    // the SERIALIZABLE level whenever an outer @Transactional already opened a
    // READ_COMMITTED connection (e.g. TelegramLoginService.handleBotCallback).
    // Two concurrent callers could both pass the cooldown/rate-limit checks
    // before either committed. A fresh connection isolates the rate-limit
    // logic at the level the annotation advertises.
    @Transactional(isolation = Isolation.SERIALIZABLE, propagation = Propagation.REQUIRES_NEW)
    fun generate(identifier: String, type: OtpType): OtpIssue {
        val now = Instant.now(clock)

        // Cooldown: prevent requesting too frequently
        val lastOtp = otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc(identifier, type)
        if (lastOtp != null && lastOtp.createdAt.plusSeconds(cooldownSeconds).isAfter(now)) {
            throw BusinessRuleException("Подождите перед повторным запросом кода", ErrorCode.OTP_COOLDOWN)
        }

        val since = now.minusSeconds(requestLimitWindowSeconds)
        val recentCount = otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(identifier, type, since)
        if (recentCount >= requestLimit) {
            throw BusinessRuleException("Слишком много запросов кода", ErrorCode.OTP_RATE_LIMITED)
        }

        val code = if (fixedCode.isNotBlank() && isTestIdentifier(identifier)) {
            log.warn("[E2E] Fixed OTP used for {}", identifier)
            fixedCode
        } else {
            generateRandomCode()
        }

        val codeHash = hashCode(identifier, code)
        val expiresAt = now.plusSeconds(ttlSeconds)

        val saved = otpCodeRepository.save(
            OtpCode(
                identifier = identifier,
                type = type,
                codeHash = codeHash,
                maxAttempts = maxAttempts,
                expiresAt = expiresAt,
                createdAt = now,
            ),
        )

        return OtpIssue(otpId = saved.id!!, code = code, expiresAt = expiresAt)
    }

    /**
     * Hard-delete a single just-issued OTP row by id. Called by the request
     * path when *delivery* fails (SMS / Telegram-Gateway provider error):
     * because [generate] commits in its own REQUIRES_NEW transaction, the row
     * survives the caller's rollback and its `createdAt` would otherwise keep
     * the cooldown / rate-limit window armed — locking the user out of an
     * immediate retry even though no code ever reached them (the user-visible
     * "500, then 409 on retry"). Removing the row resets both the cooldown and
     * the request-budget slot, which is the correct accounting for a send that
     * never happened.
     *
     * REQUIRES_NEW so the delete commits independently of the caller's (failed)
     * transaction, mirroring [generate]. Idempotent — a missing id is a no-op
     * (a concurrent verify or the retention reaper may have removed it).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun discard(otpId: UUID) {
        if (otpCodeRepository.existsById(otpId)) {
            otpCodeRepository.deleteById(otpId)
        }
    }

    /**
     * REQUIRES_NEW so the attempts++ increment on a wrong code commits
     * independently of the caller's transaction. With the default REQUIRED
     * propagation, a wrong-code call would do attempts++ → save → return
     * false → caller throws BadCredentialsException → entire parent
     * transaction (verifyPhoneOtp) rolls back → the increment is undone.
     * That made max_attempts (5) effectively unreachable: an attacker
     * could brute-force OTPs within the 5-min TTL without ever locking
     * the OTP. The rate limiter at 10 verify/min/IP saved us in practice,
     * but the in-band defense was inert. With REQUIRES_NEW the inner
     * transaction commits regardless of caller outcome, so wrong-code
     * accounting is durable and max_attempts actually fires.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun verify(identifier: String, type: OtpType, rawCode: String): Boolean {
        val now = Instant.now(clock)
        val otpCode = otpCodeRepository.findLatestUnverifiedForUpdate(
            identifier, type,
        ) ?: return false

        if (otpCode.expiresAt.isBefore(now)) {
            throw BusinessRuleException("Код истёк или не найден", ErrorCode.OTP_EXPIRED)
        }

        if (otpCode.attempts >= otpCode.maxAttempts) {
            throw BusinessRuleException("Слишком много попыток", ErrorCode.OTP_MAX_ATTEMPTS)
        }

        val inputHash = hashCode(identifier, rawCode)
        // Constant-time comparison on fixed-length HMAC-SHA256/SHA-256 Base64 hashes.
        // Defense-in-depth: rate limiting (3 req/10min) + max 5 attempts already mitigate timing attacks,
        // but MessageDigest.isEqual provides cryptographic-grade timing safety regardless.
        if (java.security.MessageDigest.isEqual(
                inputHash.toByteArray(Charsets.UTF_8),
                otpCode.codeHash.toByteArray(Charsets.UTF_8),
            )
        ) {
            otpCode.verifiedAt = now
            otpCodeRepository.save(otpCode)
            return true
        }

        otpCode.attempts++
        otpCodeRepository.save(otpCode)
        return false
    }

    private fun isTestIdentifier(identifier: String): Boolean =
        testPhoneRegex.matches(identifier) || testEmailRegex.matches(identifier)

    private fun generateRandomCode(): String {
        val bound = Math.pow(10.0, codeLength.toDouble()).toInt()
        val code = secureRandom.nextInt(bound)
        return code.toString().padStart(codeLength, '0')
    }

    // HMAC-SHA256(pepper, "identifier:code") — identifier binding prevents same-code collisions,
    // pepper prevents offline rainbow-table attacks on the otp_codes table.
    // Falls back to plain SHA-256 only when pepper is blank (dev/test only; init() enforces this).
    private fun hashCode(identifier: String, code: String): String {
        val payload = "$identifier:$code".toByteArray(StandardCharsets.UTF_8)
        val hash = if (pepper.isNotBlank()) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(pepper.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            mac.doFinal(payload)
        } else {
            MessageDigest.getInstance("SHA-256").digest(payload)
        }
        return Base64.getEncoder().encodeToString(hash)
    }
}
