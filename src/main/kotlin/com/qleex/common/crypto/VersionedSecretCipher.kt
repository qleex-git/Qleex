package com.qleex.common.crypto

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM at-rest cipher with a 1-byte **key-version** prefix so secrets can be re-keyed (rotation)
 * unambiguously: every ciphertext records which key encrypted it. Used by the credential-encryption
 * services ([com.qleex.calendarsync.CalendarSyncEncryptionService],
 * [com.qleex.payments.payout.PayoutEncryptionService]) — one tested implementation, no divergence.
 *
 * Wire format (after Base64-decode):  `[version:1][iv:12][ciphertext+tag]`
 * Legacy format (pre-versioning):     `[iv:12][ciphertext+tag]`  (no version byte)
 *
 * **Decrypt is dual-format and self-disambiguating via the GCM auth tag.** It first tries to read
 * `byte[0]` as a known key version; if that key's decrypt fails the tag (e.g. a legacy IV whose first
 * byte coincidentally equals a known version) it falls back to the legacy parse with the v1 key. A
 * wrong parse can NEVER silently succeed — GCM authentication makes a false tag match a 1/2^128 event.
 * So this is safe whether or not legacy (unversioned) rows exist, and through a rotation window where
 * old + new keys coexist.
 *
 * Build via [fromConfig]. With no keys configured the cipher is a passthrough (no-op) — callers MUST
 * gate that to the feature-disabled case only (never store/return a real credential in plaintext).
 */
class VersionedSecretCipher private constructor(
    private val currentVersion: Int,
    private val keysByVersion: Map<Int, SecretKeySpec>,
) {
    /** True once at least one key is configured (encrypt/decrypt do real crypto rather than passthrough). */
    val isConfigured: Boolean get() = keysByVersion.isNotEmpty()

    private val currentKey: SecretKeySpec? get() = keysByVersion[currentVersion]

    /** Key for an unversioned legacy row: the v1 key if present, else the current key (fresh deploy). */
    private val legacyKey: SecretKeySpec? get() = keysByVersion[LEGACY_VERSION] ?: currentKey

    fun encrypt(plaintext: String): String {
        val key = currentKey ?: return plaintext // passthrough — caller gates this to disabled-feature
        val iv = ByteArray(GCM_IV_LENGTH).also { SECURE_RANDOM.nextBytes(it) }
        val ct = cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(byteArrayOf(currentVersion.toByte()) + iv + ct)
    }

    fun decrypt(stored: String): String {
        if (keysByVersion.isEmpty()) return stored // passthrough
        val raw = try {
            Base64.getDecoder().decode(stored)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("malformed (non-Base64) ciphertext", e)
        }
        // Smallest valid blob is [iv:12][tag:16] (legacy, empty plaintext). Guard BEFORE indexing raw[0]
        // so empty / garbage / truncated input fails as a GeneralSecurityException, never AIOOBE.
        if (raw.size < GCM_IV_LENGTH + GCM_TAG_BYTES) {
            throw GeneralSecurityException("ciphertext too short to be valid")
        }
        // Versioned attempt: byte[0] is a known key version AND there's room for [v][iv][≥tag].
        val version = raw[0].toInt() and 0xff
        val versionedKey = keysByVersion[version]
        if (versionedKey != null && raw.size >= 1 + GCM_IV_LENGTH + GCM_TAG_BYTES) {
            try {
                return decryptWith(versionedKey, raw, offset = 1)
            } catch (_: GeneralSecurityException) {
                // byte[0] coincidentally matched a known version on an unversioned legacy row → fall back.
            }
        }
        // Legacy parse: [iv][ct], decrypted with the original (v1) key.
        val key = legacyKey ?: throw GeneralSecurityException("VersionedSecretCipher: no key for decrypt")
        return decryptWith(key, raw, offset = 0)
    }

    private fun decryptWith(key: SecretKeySpec, raw: ByteArray, offset: Int): String {
        // Consistent exception type (the `decrypt` top-guard already ensures this holds; defensive).
        if (raw.size < offset + GCM_IV_LENGTH + GCM_TAG_BYTES) {
            throw GeneralSecurityException("ciphertext too short to be valid")
        }
        val iv = raw.copyOfRange(offset, offset + GCM_IV_LENGTH)
        val ct = raw.copyOfRange(offset + GCM_IV_LENGTH, raw.size)
        return String(cipher(Cipher.DECRYPT_MODE, key, iv).doFinal(ct), Charsets.UTF_8)
    }

    private fun cipher(mode: Int, key: SecretKeySpec, iv: ByteArray): Cipher =
        Cipher.getInstance(ALGORITHM).apply { init(mode, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)) }

    companion object {
        private const val ALGORITHM = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_LENGTH_BITS / 8
        private const val LEGACY_VERSION = 1
        private val SECURE_RANDOM = SecureRandom()

        /**
         * @param primaryKeyBase64 the current encrypt key (Base64 AES key); blank → passthrough cipher.
         * @param currentVersion the version byte [encrypt] stamps (1..255).
         * @param additionalKeysBase64 OLD keys retained for decrypt during a rotation window (version→Base64).
         */
        fun fromConfig(
            primaryKeyBase64: String,
            currentVersion: Int,
            additionalKeysBase64: Map<Int, String>,
        ): VersionedSecretCipher {
            require(currentVersion in 1..255) { "key version must be in 1..255, got $currentVersion" }
            val keys = HashMap<Int, SecretKeySpec>()
            additionalKeysBase64.forEach { (ver, b64) ->
                require(ver in 1..255) { "key version must be in 1..255, got $ver" }
                if (b64.isNotBlank()) keys[ver] = SecretKeySpec(Base64.getDecoder().decode(b64.trim()), "AES")
            }
            // The primary key wins for its version (it is the encrypt key).
            if (primaryKeyBase64.isNotBlank()) {
                keys[currentVersion] = SecretKeySpec(Base64.getDecoder().decode(primaryKeyBase64.trim()), "AES")
            }
            return VersionedSecretCipher(currentVersion, keys)
        }

        /**
         * Parse a `"ver:base64,ver:base64"` config string into a version→key map. Blank → empty map.
         * Each entry must be `<int 1..255>:<base64>`; malformed entries throw (fail-fast on misconfig).
         */
        fun parseKeyMap(raw: String): Map<Int, String> {
            if (raw.isBlank()) return emptyMap()
            return raw.split(',').filter { it.isNotBlank() }.associate { entry ->
                val sep = entry.indexOf(':')
                require(sep > 0) { "decryption-keys entry must be 'version:base64', got '$entry'" }
                val version = entry.substring(0, sep).trim().toIntOrNull()
                    ?: throw IllegalArgumentException("decryption-keys version must be an int, got '$entry'")
                version to entry.substring(sep + 1).trim()
            }
        }
    }
}
