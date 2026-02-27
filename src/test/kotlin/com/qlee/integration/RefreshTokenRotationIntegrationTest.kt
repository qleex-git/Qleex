package com.qlee.integration

import com.qlee.auth.AuthService
import com.qlee.auth.dto.PhoneOtpVerifyDto
import com.qlee.auth.dto.RefreshRequestDto
import com.qlee.auth.otp.OtpCodeService
import com.qlee.auth.otp.OtpType
import com.qlee.users.repository.RefreshTokenRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.authentication.BadCredentialsException

class RefreshTokenRotationIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var authService: AuthService

    @Autowired
    lateinit var otpCodeService: OtpCodeService

    @Autowired
    lateinit var refreshTokenRepository: RefreshTokenRepository

    @Test
    fun `refresh token rotation deletes old token and creates new one`() {
        // Generate and verify OTP to get initial tokens
        val phone = "+79990000001"
        val code = otpCodeService.generate(phone, OtpType.PHONE)
        val initialResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code))

        val oldRefreshToken = initialResponse.refreshToken

        // Rotate refresh token
        val rotatedResponse = authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // New token is different from old
        assertNotEquals(oldRefreshToken, rotatedResponse.refreshToken)

        // Exactly 1 token in DB (old was deleted, new was created)
        val allTokens = refreshTokenRepository.findAll()
        assertEquals(1, allTokens.size)

        // The new refresh token works for another rotation
        val secondRotation = authService.refresh(RefreshRequestDto(refreshToken = rotatedResponse.refreshToken))
        assertNotNull(secondRotation.accessToken)
        assertNotNull(secondRotation.refreshToken)
    }

    @Test
    fun `reusing old refresh token after rotation throws BadCredentialsException`() {
        // Generate and verify OTP to get initial tokens
        val phone = "+79990000001"
        val code = otpCodeService.generate(phone, OtpType.PHONE)
        val initialResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code))

        val oldRefreshToken = initialResponse.refreshToken

        // Rotate — old token is now invalid
        authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // Reusing old token should fail
        assertThrows<BadCredentialsException> {
            authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))
        }
    }

    @Test
    fun `verifyPhoneOtp creates new user first time and finds existing second time`() {
        val phone = "+79990000002"

        // First OTP — new user
        val code1 = otpCodeService.generate(phone, OtpType.PHONE)
        val firstResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code1))

        assertTrue(firstResponse.isNewUser)
        assertNotNull(firstResponse.accessToken)
        assertNotNull(firstResponse.refreshToken)

        // Second OTP — existing user
        val code2 = otpCodeService.generate(phone, OtpType.PHONE)
        val secondResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code2))

        assertFalse(secondResponse.isNewUser)
        assertNotNull(secondResponse.accessToken)
        assertNotNull(secondResponse.refreshToken)
    }
}
