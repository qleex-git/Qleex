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
    fun `maskPhone keeps country-code prefix, drops subscriber suffix`() {
        // Suffix-digits no longer leak — was "+7***4567" until final-audit PII tightening.
        assertEquals("+7***", PiiMasker.maskPhone("+79991234567"))
    }

    @Test
    fun `maskPhone handles 1-char phone`() {
        assertEquals("***", PiiMasker.maskPhone("x"))
    }

    @Test
    fun `maskPhone 3-digit phone returns generic take-2 plus stars`() {
        // Preserves pre-fix behaviour for very short inputs — "12***".
        assertEquals("12***", PiiMasker.maskPhone("123"))
    }
}
