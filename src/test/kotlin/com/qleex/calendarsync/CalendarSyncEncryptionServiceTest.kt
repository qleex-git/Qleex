package com.qleex.calendarsync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class CalendarSyncEncryptionServiceTest {

    // Valid 256-bit AES keys, Base64-encoded.
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val key2 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 9).toByte() })

    @Test
    fun `round-trips a credential with a key`() {
        val svc = CalendarSyncEncryptionService(key, syncEnabled = true)
        val secret = "caldav-app-password-aBc123"

        val enc = svc.encrypt(secret)

        assertTrue(svc.isConfigured)
        assertNotEquals(secret, enc, "ciphertext must not equal plaintext")
        assertEquals(secret, svc.decrypt(enc))
    }

    @Test
    fun `re-encrypting the same plaintext yields different ciphertext (random IV)`() {
        val svc = CalendarSyncEncryptionService(key, syncEnabled = true)
        assertNotEquals(svc.encrypt("same"), svc.encrypt("same"))
    }

    @Test
    fun `passthrough when no key is configured (dev or disabled)`() {
        val svc = CalendarSyncEncryptionService("", syncEnabled = false)
        assertFalse(svc.isConfigured)
        assertEquals("plain", svc.encrypt("plain"))
        assertEquals("plain", svc.decrypt("plain"))
    }

    @Test
    fun `fails fast at startup when enabled but no key — refuses plaintext credential storage`() {
        val svc = CalendarSyncEncryptionService("", syncEnabled = true)
        assertThrows<IllegalStateException> { svc.validateConfig() }
    }

    @Test
    fun `startup validation passes when enabled with a key`() {
        val svc = CalendarSyncEncryptionService(key, syncEnabled = true)
        svc.validateConfig() // must not throw
        assertTrue(svc.isConfigured)
    }

    @Test
    fun `encrypt and decrypt fail closed when enabled but no key (defence-in-depth)`() {
        // Even if the @PostConstruct gate were bypassed, an enabled service must never touch plaintext.
        val svc = CalendarSyncEncryptionService("", syncEnabled = true)
        assertThrows<IllegalStateException> { svc.encrypt("secret") }
        assertThrows<IllegalStateException> { svc.decrypt("secret") }
    }

    @Test
    fun `decrypts a legacy unversioned credential (backward compatible)`() {
        val svc = CalendarSyncEncryptionService(key, syncEnabled = true)
        assertEquals("old-caldav-pw", svc.decrypt(legacyEncrypt(key, "old-caldav-pw")))
    }

    @Test
    fun `after key rotation a row written by the previous key still decrypts`() {
        val v1Row = CalendarSyncEncryptionService(key, syncEnabled = true).encrypt("pre-rotation-pw")
        // Rotate: new current key at version 2, retain the old key (v1) for the decrypt window.
        val rotated = CalendarSyncEncryptionService(
            key2, encryptionKeyVersion = 2, decryptionKeysRaw = "1:$key", syncEnabled = true,
        )
        assertEquals("pre-rotation-pw", rotated.decrypt(v1Row), "row written by the old key must still decrypt")
        assertEquals("post", rotated.decrypt(rotated.encrypt("post")), "new rows round-trip on the new key")
    }

    /** Produce an OLD-format `Base64([iv][ct])` ciphertext (no version byte) to prove backward-compat. */
    private fun legacyEncrypt(keyB64: String, plaintext: String): String {
        val k = SecretKeySpec(Base64.getDecoder().decode(keyB64), "AES")
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
    }
}
