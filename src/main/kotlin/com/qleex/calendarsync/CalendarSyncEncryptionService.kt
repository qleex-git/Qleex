package com.qleex.calendarsync

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * T2.2 — AES-GCM at-rest encryption for external-calendar credentials (CalDAV app-passwords / OAuth
 * refresh tokens). Same construction as [com.qleex.payments.payout.PayoutEncryptionService] but with
 * its OWN key + enable-gate — a calendar credential leak has a different blast radius than a payout
 * one, so the keys are deliberately not shared.
 *
 * Output = Base64(iv ++ ciphertext), stored in the plain-text `secret_encrypted` column. Passthrough
 * (no-op) when no key is set — acceptable ONLY while the feature is disabled; the @PostConstruct gate
 * refuses to start a prod deploy that has calendar-sync ON but no key (no plaintext credential storage).
 */
@Service
class CalendarSyncEncryptionService(
    @Value("\${app.calendarsync.encryption-key:}") private val encryptionKeyBase64: String,
    @Value("\${app.calendarsync.enabled:false}") private val syncEnabled: Boolean,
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

    // SecureRandom is thread-safe + expensive to seed → one shared instance, not one per encrypt().
    private val secureRandom = SecureRandom()

    @PostConstruct
    fun validateConfig() {
        if (syncEnabled && !isConfigured) {
            throw IllegalStateException(
                "app.calendarsync.encryption-key must be set when app.calendarsync.enabled=true. " +
                    "Refusing to start — storing external-calendar credentials in plaintext is not acceptable.",
            )
        }
        if (!isConfigured) {
            log.warn(
                "CalendarSyncEncryptionService is in PASSTHROUGH mode (no encryption-key set). " +
                    "Acceptable only when calendar sync is disabled — current calendarsync.enabled={}.",
                syncEnabled,
            )
        }
    }

    fun encrypt(plaintext: String): String {
        val key = secretKey ?: return passthroughOrThrow(plaintext)
        val iv = ByteArray(GCM_IV_LENGTH).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + ciphertext)
    }

    fun decrypt(ciphertext: String): String {
        val key = secretKey ?: return passthroughOrThrow(ciphertext)
        val combined = Base64.getDecoder().decode(ciphertext)
        require(combined.size > GCM_IV_LENGTH) { "CalDAV credential ciphertext is too short to be valid" }
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val encrypted = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    /**
     * No key configured: passthrough is acceptable ONLY when the feature is disabled (dev / off). If the
     * feature is enabled we must NEVER read or write a credential in plaintext — fail closed. The
     * @PostConstruct gate already prevents an enabled-without-key startup; this keeps the invariant
     * locally enforced even if that gate is ever bypassed.
     */
    private fun passthroughOrThrow(value: String): String {
        check(!syncEnabled) {
            "calendar-sync is enabled but no encryption-key is configured — refusing to handle a " +
                "credential in plaintext"
        }
        return value
    }

    val isConfigured: Boolean get() = secretKey != null
}
