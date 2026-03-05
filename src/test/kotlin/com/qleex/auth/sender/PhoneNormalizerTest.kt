package com.qleex.auth.sender

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PhoneNormalizerTest {

    @Test
    fun `normalizes +7 999 111-22-33`() {
        assertEquals("+79991112233", PhoneNormalizer.normalize("+7 999 111-22-33"))
    }

    @Test
    fun `normalizes 8(999)1112233`() {
        assertEquals("+79991112233", PhoneNormalizer.normalize("8(999)1112233"))
    }

    @Test
    fun `normalizes 10 digits without country code`() {
        assertEquals("+79991112233", PhoneNormalizer.normalize("9991112233"))
    }

    @Test
    fun `normalizes 79991112233`() {
        assertEquals("+79991112233", PhoneNormalizer.normalize("79991112233"))
    }

    @Test
    fun `normalizes +7 (999) 111 22 33`() {
        assertEquals("+79991112233", PhoneNormalizer.normalize("+7 (999) 111 22 33"))
    }

    @Test
    fun `normalizes already normalized number`() {
        assertEquals("+79991112233", PhoneNormalizer.normalize("+79991112233"))
    }

    @Test
    fun `throws on empty string`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            PhoneNormalizer.normalize("")
        }
        assertEquals(ErrorCode.OTP_INVALID_IDENTIFIER, ex.errorCode)
    }

    @Test
    fun `throws on non-Russian number`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            PhoneNormalizer.normalize("+1234567890")
        }
        assertEquals(ErrorCode.OTP_INVALID_IDENTIFIER, ex.errorCode)
    }

    @Test
    fun `throws on too short number`() {
        assertThrows(BusinessRuleException::class.java) {
            PhoneNormalizer.normalize("123")
        }
    }

    @Test
    fun `throws on too long number`() {
        assertThrows(BusinessRuleException::class.java) {
            PhoneNormalizer.normalize("+7999111223344")
        }
    }
}
