package com.qleex.payments.payout

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.core.env.Environment

class PayoutConfigTest {

    @Test
    fun `validateEncryption throws when prod + enabled + no encryption key`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))
        val encryptionService = PayoutEncryptionService("", payoutsEnabled = false)

        val config = PayoutConfig(
            properties = PayoutProperties(enabled = true),
            encryptionService = encryptionService,
            env = env,
        )

        assertThrows<IllegalStateException> {
            config.validateEncryption()
        }
    }

    @Test
    fun `validateEncryption passes when prod + enabled + key configured`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))
        // 32-byte AES key base64-encoded
        val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val encryptionService = PayoutEncryptionService(key, payoutsEnabled = false)

        val config = PayoutConfig(
            properties = PayoutProperties(enabled = true),
            encryptionService = encryptionService,
            env = env,
        )

        assertDoesNotThrow {
            config.validateEncryption()
        }
    }

    @Test
    fun `validateEncryption passes when payouts disabled in prod`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))
        val encryptionService = PayoutEncryptionService("", payoutsEnabled = false)

        val config = PayoutConfig(
            properties = PayoutProperties(enabled = false),
            encryptionService = encryptionService,
            env = env,
        )

        assertDoesNotThrow {
            config.validateEncryption()
        }
    }

    @Test
    fun `validateEncryption passes when not prod profile`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("local"))
        val encryptionService = PayoutEncryptionService("", payoutsEnabled = false)

        val config = PayoutConfig(
            properties = PayoutProperties(enabled = true),
            encryptionService = encryptionService,
            env = env,
        )

        assertDoesNotThrow {
            config.validateEncryption()
        }
    }
}
