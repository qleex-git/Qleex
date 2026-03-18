package com.qleex.notifications.contact

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PiiMaskerTest {

    @Test
    fun `maskEmail masks local part`() {
        assertEquals("u***@example.com", PiiMasker.maskEmail("user@example.com"))
    }

    @Test
    fun `maskEmail handles short local`() {
        assertEquals("***@x.com", PiiMasker.maskEmail("ab@x.com"))
    }

    @Test
    fun `maskPhone preserves prefix and suffix`() {
        assertEquals("+7***4567", PiiMasker.maskPhone("+79991234567"))
    }

    @Test
    fun `maskPhone handles short phone`() {
        assertEquals("***", PiiMasker.maskPhone("123"))
    }
}
