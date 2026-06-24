package com.qleex.payments.payout

import com.qleex.common.crypto.VersionedSecretCipher
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * AES-256-GCM at-rest encryption for payout credentials (card numbers / bank accounts). Delegates the
 * crypto to the shared [VersionedSecretCipher]; its own key set + enable-gate (separate blast radius
 * from calendar-sync, so the keys are deliberately not shared).
 *
 * Ciphertext carries a 1-byte key-version prefix so the payout key can be ROTATED: deploy a new
 * `encryption-key` at a higher `encryption-key-version` and keep the old key(s) in `decryption-keys`
 * (`"1:<old-base64>"`) for the re-encrypt window. Decrypt is dual-format (also reads pre-versioning rows).
 */
@Service
class PayoutEncryptionService(
    @Value("\${app.payouts.encryption-key:}") encryptionKeyBase64: String,
    @Value("\${app.payouts.encryption-key-version:1}") encryptionKeyVersion: Int = 1,
    @Value("\${app.payouts.decryption-keys:}") decryptionKeysRaw: String = "",
    @Value("\${app.payouts.enabled:false}") private val payoutsEnabled: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val cipher = VersionedSecretCipher.fromConfig(
        encryptionKeyBase64, encryptionKeyVersion, VersionedSecretCipher.parseKeyMap(decryptionKeysRaw),
    )

    /**
     * F62: fail-fast at startup if payouts are enabled but no encryption key is configured. The class
     * otherwise transparently passes plaintext through `encrypt`/`decrypt` for dev convenience — only safe
     * when `app.payouts.enabled=false`. A misconfigured prod deploy would otherwise silently persist card
     * numbers + bank accounts in plaintext.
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

    fun encrypt(plaintext: String): String =
        if (cipher.isConfigured) cipher.encrypt(plaintext) else passthroughOrThrow(plaintext)

    fun decrypt(stored: String): String =
        if (cipher.isConfigured) cipher.decrypt(stored) else passthroughOrThrow(stored)

    /**
     * No key configured: passthrough is acceptable ONLY when payouts are disabled (dev / off). If payouts
     * are enabled we must NEVER read or write a credential in plaintext — fail closed (defence in depth on
     * top of the @PostConstruct startup gate).
     */
    private fun passthroughOrThrow(value: String): String {
        check(!payoutsEnabled) {
            "payouts are enabled but no encryption-key is configured — refusing to handle a " +
                "credential in plaintext"
        }
        return value
    }

    val isConfigured: Boolean get() = cipher.isConfigured
}
