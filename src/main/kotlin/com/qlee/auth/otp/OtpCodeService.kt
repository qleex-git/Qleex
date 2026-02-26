package com.qlee.auth.otp

import com.qlee.common.exception.BusinessRuleException
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

@Service
class OtpCodeService(
    private val otpCodeRepository: OtpCodeRepository,
    @Value("\${app.auth.otp.code-length}") private val codeLength: Int,
    @Value("\${app.auth.otp.ttl-seconds}") private val ttlSeconds: Long,
    @Value("\${app.auth.otp.max-attempts}") private val maxAttempts: Int,
    @Value("\${app.auth.otp.request-limit}") private val requestLimit: Long,
    @Value("\${app.auth.otp.request-limit-window-seconds}") private val requestLimitWindowSeconds: Long,
) {
    private val secureRandom = SecureRandom()

    @Transactional
    fun generate(identifier: String, type: OtpType): String {
        val since = Instant.now().minusSeconds(requestLimitWindowSeconds)
        val recentCount = otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(identifier, type, since)
        if (recentCount >= requestLimit) {
            throw BusinessRuleException("Too many OTP requests")
        }

        val code = generateRandomCode()
        val codeHash = hashCode(code)

        otpCodeRepository.save(
            OtpCode(
                identifier = identifier,
                type = type,
                codeHash = codeHash,
                maxAttempts = maxAttempts,
                expiresAt = Instant.now().plusSeconds(ttlSeconds),
            ),
        )

        return code
    }

    @Transactional
    fun verify(identifier: String, type: OtpType, rawCode: String): Boolean {
        val otpCode = otpCodeRepository.findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
            identifier, type,
        ) ?: return false

        if (otpCode.expiresAt.isBefore(Instant.now())) {
            return false
        }

        if (otpCode.attempts >= otpCode.maxAttempts) {
            return false
        }

        val inputHash = hashCode(rawCode)
        if (inputHash == otpCode.codeHash) {
            otpCode.verifiedAt = Instant.now()
            otpCodeRepository.save(otpCode)
            return true
        }

        otpCode.attempts++
        otpCodeRepository.save(otpCode)
        return false
    }

    private fun generateRandomCode(): String {
        val bound = Math.pow(10.0, codeLength.toDouble()).toInt()
        val code = secureRandom.nextInt(bound)
        return code.toString().padStart(codeLength, '0')
    }

    private fun hashCode(code: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(code.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(hash)
    }
}
