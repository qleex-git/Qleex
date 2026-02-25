package com.qlee.auth

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class OtpServiceTest {

    private val otpService = OtpService()

    @Test
    fun `verifyOtp returns true for code 0000`() {
        assertTrue(otpService.verifyOtp("+79991234567", "0000"))
    }

    @Test
    fun `verifyOtp returns false for wrong code`() {
        assertFalse(otpService.verifyOtp("+79991234567", "1234"))
    }

    @Test
    fun `verifyOtp returns false for empty code`() {
        assertFalse(otpService.verifyOtp("+79991234567", ""))
    }

    @Test
    fun `sendOtp does not throw`() {
        assertDoesNotThrow { otpService.sendOtp("+79991234567") }
    }
}
