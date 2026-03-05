package com.qleex.auth.sender

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class EmailNormalizerTest {

    @Test
    fun `trims whitespace and lowercases`() {
        assertEquals("user@example.com", EmailNormalizer.normalize("  User@Example.COM  "))
    }

    @Test
    fun `already normalized email passes through`() {
        assertEquals("user@example.com", EmailNormalizer.normalize("user@example.com"))
    }

    @Test
    fun `throws on invalid email`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            EmailNormalizer.normalize("not-an-email")
        }
        assertEquals(ErrorCode.OTP_INVALID_IDENTIFIER, ex.errorCode)
    }
}
