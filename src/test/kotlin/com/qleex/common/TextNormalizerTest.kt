package com.qleex.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TextNormalizerTest {

    @Test
    fun `escapeLike escapes percent so it matches literally`() {
        assertEquals("50\\%", TextNormalizer.escapeLike("50%"))
    }

    @Test
    fun `escapeLike escapes underscore so it matches literally`() {
        assertEquals("a\\_b", TextNormalizer.escapeLike("a_b"))
    }

    @Test
    fun `escapeLike escapes the backslash first so replacements do not compound`() {
        // "\\%" must become "\\\\\\%" (escaped backslash + escaped percent), NOT a double-escaped percent.
        assertEquals("\\\\\\%", TextNormalizer.escapeLike("\\%"))
    }

    @Test
    fun `escapeLike leaves an ordinary name untouched`() {
        assertEquals("Анна Иванова", TextNormalizer.escapeLike("Анна Иванова"))
    }
}
