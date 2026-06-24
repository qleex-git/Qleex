package com.qleex.calendarsync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64

class CalendarSyncEncryptionServiceTest {

    // A valid 256-bit AES key, Base64-encoded.
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })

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
}
