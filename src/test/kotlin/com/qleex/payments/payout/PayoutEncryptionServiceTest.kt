package com.qleex.payments.payout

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

class PayoutEncryptionServiceTest {

    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })

    @Test
    fun `round-trips a payout credential with a key`() {
        val svc = PayoutEncryptionService(key, payoutsEnabled = true)
        val secret = "40817810099910004312" // a bank account number
        val enc = svc.encrypt(secret)
        assertTrue(svc.isConfigured)
        assertNotEquals(secret, enc, "ciphertext must not equal plaintext")
        assertEquals(secret, svc.decrypt(enc))
    }

    @Test
    fun `passthrough when no key is configured (payouts disabled)`() {
        val svc = PayoutEncryptionService("", payoutsEnabled = false)
        assertFalse(svc.isConfigured)
        assertEquals("plain", svc.encrypt("plain"))
        assertEquals("plain", svc.decrypt("plain"))
    }

    @Test
    fun `fails fast at startup when enabled but no key`() {
        assertThrows<IllegalStateException> { PayoutEncryptionService("", payoutsEnabled = true).validateConfig() }
    }

    @Test
    fun `encrypt and decrypt fail closed when enabled but no key (defence-in-depth)`() {
        val svc = PayoutEncryptionService("", payoutsEnabled = true)
        assertThrows<IllegalStateException> { svc.encrypt("4111111111111111") }
        assertThrows<IllegalStateException> { svc.decrypt("4111111111111111") }
    }

    @Test
    fun `decrypts a legacy unversioned credential (backward compatible)`() {
        val svc = PayoutEncryptionService(key, payoutsEnabled = true)
        assertEquals("legacy-acct", svc.decrypt(legacyEncrypt(key, "legacy-acct")))
    }

    /** Produce an OLD-format `Base64([iv][ct])` ciphertext (no version byte) to prove backward-compat. */
    private fun legacyEncrypt(keyB64: String, plaintext: String): String {
        val k = SecretKeySpec(Base64.getDecoder().decode(keyB64), "AES")
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
    }
}
