package com.qleex.payments

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.core.env.Environment

@ExtendWith(MockitoExtension::class)
class PaymentProviderValidatorTest {

    @Test
    fun `throws when STUB on prod profile and payments enabled`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))

        assertThrows(IllegalStateException::class.java) {
            PaymentProviderValidator("STUB", true, env).validate()
        }
    }

    @Test
    fun `passes when STUB on prod profile but payments disabled`() {
        // Offline Settlement Mode launch posture: payments off → STUB is correct.
        // paymentsEnabled=false short-circuits the guard before activeProfiles is
        // ever read, so stubbing the profile here would be an unnecessary stubbing.
        val env = mock<Environment>()

        assertDoesNotThrow {
            PaymentProviderValidator("STUB", false, env).validate()
        }
    }

    @Test
    fun `passes when TBANK on prod profile and payments enabled`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))

        assertDoesNotThrow {
            PaymentProviderValidator("TBANK", true, env).validate()
        }
    }

    @Test
    fun `passes when STUB on non-prod profile`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("local"))

        assertDoesNotThrow {
            PaymentProviderValidator("STUB", true, env).validate()
        }
    }

    @Test
    fun `passes when no active profiles`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(emptyArray())

        assertDoesNotThrow {
            PaymentProviderValidator("STUB", true, env).validate()
        }
    }
}
