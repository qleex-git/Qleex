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
    fun `throws when STUB on prod profile`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))

        assertThrows(IllegalStateException::class.java) {
            PaymentProviderValidator("STUB", env).validate()
        }
    }

    @Test
    fun `passes when YOOKASSA on prod profile`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))

        assertDoesNotThrow {
            PaymentProviderValidator("YOOKASSA", env).validate()
        }
    }

    @Test
    fun `passes when STUB on non-prod profile`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("local"))

        assertDoesNotThrow {
            PaymentProviderValidator("STUB", env).validate()
        }
    }

    @Test
    fun `passes when no active profiles`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(emptyArray())

        assertDoesNotThrow {
            PaymentProviderValidator("STUB", env).validate()
        }
    }
}
