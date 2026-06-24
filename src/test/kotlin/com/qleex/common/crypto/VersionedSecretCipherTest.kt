package com.qleex.common.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class VersionedSecretCipherTest {

    private val keyV1 = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val keyV2 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 7).toByte() })

    private fun cipher(primary: String = keyV1, version: Int = 1, extra: Map<Int, String> = emptyMap()) =
        VersionedSecretCipher.fromConfig(primary, version, extra)

    /** Produce an OLD-format `Base64([iv][ct])` ciphertext (no version byte) to prove backward-compat. */
    private fun legacyEncrypt(keyB64: String, plaintext: String, forceIvFirstByte: Byte? = null): String {
        val key = SecretKeySpec(Base64.getDecoder().decode(keyB64), "AES")
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        if (forceIvFirstByte != null) iv[0] = forceIvFirstByte
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `round-trips and stamps the key-version byte`() {
        val c = cipher()
        val enc = c.encrypt("caldav-app-password")
        assertNotEquals("caldav-app-password", enc, "ciphertext must not equal plaintext")
        assertEquals(1, Base64.getDecoder().decode(enc)[0].toInt(), "first decoded byte is the key version")
        assertEquals("caldav-app-password", c.decrypt(enc))
    }

    @Test
    fun `random IV — same plaintext yields different ciphertext`() {
        val c = cipher()
        assertNotEquals(c.encrypt("same"), c.encrypt("same"))
    }

    @Test
    fun `decrypts a LEGACY (unversioned) ciphertext — backward compatible`() {
        val c = cipher()
        assertEquals("legacy-secret", c.decrypt(legacyEncrypt(keyV1, "legacy-secret")))
    }

    @Test
    fun `decrypts a LEGACY ciphertext even when its IV byte0 collides with a known version`() {
        // Forcing IV[0]=1 makes the versioned attempt mis-parse; the GCM tag fails → legacy fallback wins.
        val c = cipher()
        assertEquals("collide", c.decrypt(legacyEncrypt(keyV1, "collide", forceIvFirstByte = 1)))
    }

    @Test
    fun `rotation — current key stamps v2, old + legacy rows still decrypt`() {
        val v1Cipher = cipher(primary = keyV1, version = 1)
        val v1Row = v1Cipher.encrypt("old-row")
        val legacyByV1 = legacyEncrypt(keyV1, "old-row")

        val rotated = cipher(primary = keyV2, version = 2, extra = mapOf(1 to keyV1))
        val newRow = rotated.encrypt("new-row")
        assertEquals(2, Base64.getDecoder().decode(newRow)[0].toInt(), "new rows are stamped v2")
        assertEquals("new-row", rotated.decrypt(newRow))
        assertEquals("old-row", rotated.decrypt(v1Row), "v1-versioned row decrypts via the retained v1 key")
        assertEquals("old-row", rotated.decrypt(legacyByV1), "unversioned legacy row decrypts via the v1 key")
    }

    @Test
    fun `cannot decrypt a version whose key is not configured`() {
        val v3Row = cipher(primary = keyV2, version = 3).encrypt("secret")
        val onlyV1 = cipher(primary = keyV1, version = 1)
        assertThrows(GeneralSecurityException::class.java) { onlyV1.decrypt(v3Row) }
    }

    @Test
    fun `passthrough when no key configured`() {
        val c = cipher(primary = "")
        assertFalse(c.isConfigured)
        assertEquals("plain", c.encrypt("plain"))
        assertEquals("plain", c.decrypt("plain"))
    }

    @Test
    fun `parseKeyMap parses entries and rejects malformed`() {
        assertEquals(mapOf(1 to "aaa", 2 to "bbb"), VersionedSecretCipher.parseKeyMap("1:aaa, 2:bbb"))
        assertEquals(emptyMap<Int, String>(), VersionedSecretCipher.parseKeyMap(""))
        assertThrows(IllegalArgumentException::class.java) { VersionedSecretCipher.parseKeyMap("no-colon") }
        assertThrows(IllegalArgumentException::class.java) { VersionedSecretCipher.parseKeyMap("x:aaa") }
    }

    @Test
    fun `rejects an out-of-range key version`() {
        assertThrows(IllegalArgumentException::class.java) { VersionedSecretCipher.fromConfig(keyV1, 0, emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { VersionedSecretCipher.fromConfig(keyV1, 256, emptyMap()) }
    }

    @Test
    fun `decrypt fails as GeneralSecurityException (not AIOOBE_IAE) on empty, non-Base64, or too-short input`() {
        val c = cipher()
        assertThrows(GeneralSecurityException::class.java) { c.decrypt("") }
        assertThrows(GeneralSecurityException::class.java) { c.decrypt("!!! not base64 !!!") }
        assertThrows(GeneralSecurityException::class.java) { c.decrypt(Base64.getEncoder().encodeToString(byteArrayOf(1))) }
        assertThrows(GeneralSecurityException::class.java) { c.decrypt(Base64.getEncoder().encodeToString(ByteArray(20))) }
    }

    @Test
    fun `round-trips with a high key version (signed-byte boundary, version 200)`() {
        val c = cipher(primary = keyV1, version = 200)
        val enc = c.encrypt("hi")
        assertEquals(200, Base64.getDecoder().decode(enc)[0].toInt() and 0xff, "version byte 200 must round-trip")
        assertEquals("hi", c.decrypt(enc))
    }
}
