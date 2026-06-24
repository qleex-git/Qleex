package com.qleex.calendarsync

import com.qleex.common.crypto.VersionedSecretCipher
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * T2.2 — AES-256-GCM at-rest encryption for external-calendar credentials (CalDAV app-passwords / OAuth
 * refresh tokens). Delegates the crypto to the shared [VersionedSecretCipher] (same construction as
 * [com.qleex.payments.payout.PayoutEncryptionService] — but its OWN key set + enable-gate; a calendar
 * credential leak has a different blast radius than a payout one, so the keys are deliberately separate).
 *
 * Ciphertext carries a 1-byte key-version prefix so the credential key can be ROTATED: deploy a new
 * `encryption-key` at a higher `encryption-key-version` and keep the old key(s) in `decryption-keys`
 * (`"1:<old-base64>"`) for the re-encrypt window. Decrypt is dual-format (also reads pre-versioning rows).
 *
 * Passthrough (no-op) ONLY when no key is set — acceptable while the feature is disabled; the
 * @PostConstruct gate refuses to start a prod deploy that has calendar-sync ON but no key, and
 * encrypt/decrypt additionally fail closed when enabled-without-key (defence in depth).
 */
@Service
class CalendarSyncEncryptionService(
    @Value("\${app.calendarsync.encryption-key:}") encryptionKeyBase64: String,
    @Value("\${app.calendarsync.encryption-key-version:1}") encryptionKeyVersion: Int = 1,
    @Value("\${app.calendarsync.decryption-keys:}") decryptionKeysRaw: String = "",
    @Value("\${app.calendarsync.enabled:false}") private val syncEnabled: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val cipher = VersionedSecretCipher.fromConfig(
        encryptionKeyBase64, encryptionKeyVersion, VersionedSecretCipher.parseKeyMap(decryptionKeysRaw),
    )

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

    fun encrypt(plaintext: String): String =
        if (cipher.isConfigured) cipher.encrypt(plaintext) else passthroughOrThrow(plaintext)

    fun decrypt(stored: String): String =
        if (cipher.isConfigured) cipher.decrypt(stored) else passthroughOrThrow(stored)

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

    val isConfigured: Boolean get() = cipher.isConfigured
}
