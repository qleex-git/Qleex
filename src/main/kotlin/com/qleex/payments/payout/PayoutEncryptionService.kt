package com.qleex.payments.payout

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Service
class PayoutEncryptionService(
    @Value("\${app.payouts.encryption-key:}") private val encryptionKeyBase64: String,
    @Value("\${app.payouts.enabled:false}") private val payoutsEnabled: Boolean,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private const val ALGORITHM = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 128
    }

    private val secretKey: SecretKeySpec? by lazy {
        if (encryptionKeyBase64.isBlank()) null
        else SecretKeySpec(Base64.getDecoder().decode(encryptionKeyBase64), "AES")
    }

    /**
     * F62: fail-fast at startup if payouts are enabled but no encryption key
     * is configured. The class otherwise transparently passes plaintext
     * through `encrypt`/`decrypt` for dev convenience — that's only safe
     * when `app.payouts.enabled=false`. A misconfigured prod deploy would
     * silently persist card numbers + bank accounts in plaintext otherwise.
     */
    @PostConstruct
    fun validateConfig() {
        if (payoutsEnabled && !isConfigured) {
            throw IllegalStateException(
                "app.payouts.encryption-key must be set when app.payouts.enabled=true. " +
                    "Refusing to start — payout-credential plaintext storage is not acceptable in prod.",
            )
        }
        if (!isConfigured) {
            log.warn(
                "PayoutEncryptionService is in PASSTHROUGH mode (no encryption-key set). " +
                    "Acceptable only when payouts are disabled — current payouts.enabled={}.",
                payoutsEnabled,
            )
        }
    }

    fun encrypt(plaintext: String): String {
        val key = secretKey ?: return plaintext // passthrough when no key configured (dev)
        val iv = ByteArray(GCM_IV_LENGTH).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = iv + ciphertext
        return Base64.getEncoder().encodeToString(combined)
    }

    fun decrypt(ciphertext: String): String {
        val key = secretKey ?: return ciphertext // passthrough when no key configured (dev)
        val combined = Base64.getDecoder().decode(ciphertext)
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val encrypted = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    val isConfigured: Boolean get() = secretKey != null
}
