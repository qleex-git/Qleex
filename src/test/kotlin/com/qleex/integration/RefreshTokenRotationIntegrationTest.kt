package com.qleex.integration

import com.qleex.auth.AuthService
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.users.repository.RefreshTokenRepository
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
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code))

        val oldRefreshToken = initialResponse.refreshToken!!

        // Rotate refresh token
        val rotatedResponse = authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // New token is different from old
        assertNotEquals(oldRefreshToken, rotatedResponse.refreshToken)

        // Exactly 1 token in DB (old was deleted, new was created)
        val allTokens = refreshTokenRepository.findAll()
        assertEquals(1, allTokens.size)

        // The new refresh token works for another rotation
        val secondRotation = authService.refresh(RefreshRequestDto(refreshToken = rotatedResponse.refreshToken!!))
        assertNotNull(secondRotation.accessToken)
        assertNotNull(secondRotation.refreshToken)
    }

    @Test
    fun `reusing old refresh token after rotation throws BadCredentialsException`() {
        // Generate and verify OTP to get initial tokens
        val phone = "+79990000001"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code))

        val oldRefreshToken = initialResponse.refreshToken!!

        // Rotate — old token is now invalid
        authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // Reusing old token should fail
        assertThrows<BadCredentialsException> {
            authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))
        }
    }

    @Test
    fun `reusing old refresh token after rotation invalidates all user sessions`() {
        val phone = "+79990000003"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code))

        val oldRefreshToken = initialResponse.refreshToken!!

        // Rotate — old token is now marked as used in Redis
        val rotatedResponse = authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // Create a second session for the same user
        val code2 = otpCodeService.generate(phone, OtpType.PHONE).code
        authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code2))

        // 2 tokens in DB: one from rotation, one from second login
        assertEquals(2, refreshTokenRepository.findAll().size)

        // Reuse old token — should fail AND delete ALL tokens for this user
        assertThrows<BadCredentialsException> {
            authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))
        }

        // All sessions invalidated
        assertEquals(0, refreshTokenRepository.findAll().size)
    }

    @Test
    fun `refresh with device mismatch throws BadCredentialsException`() {
        val phone = "+79990000004"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code, deviceId = "device-A"),
        )

        // Try refreshing with different deviceId
        assertThrows<BadCredentialsException> {
            authService.refresh(RefreshRequestDto(
                refreshToken = initialResponse.refreshToken!!,
                deviceId = "device-B",
            ))
        }

        // Token was deleted due to mismatch
        assertEquals(0, refreshTokenRepository.findAll().size)
    }

    @Test
    fun `refresh with same device succeeds`() {
        val phone = "+79990000005"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code, deviceId = "device-X"),
        )

        val result = authService.refresh(RefreshRequestDto(
            refreshToken = initialResponse.refreshToken!!,
            deviceId = "device-X",
        ))

        assertNotNull(result.accessToken)
        assertNotNull(result.refreshToken)
        assertEquals(1, refreshTokenRepository.findAll().size)
    }

    @Test
    fun `verifyPhoneOtp creates new user first time and finds existing second time`() {
        val phone = "+79990000002"

        // First OTP — new user
        val code1 = otpCodeService.generate(phone, OtpType.PHONE).code
        val firstResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code1))

        assertEquals(true, firstResponse.isNewUser)
        assertNotNull(firstResponse.accessToken)
        assertNotNull(firstResponse.refreshToken)

        // Second OTP — existing user
        val code2 = otpCodeService.generate(phone, OtpType.PHONE).code
        val secondResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code2))

        assertEquals(false, secondResponse.isNewUser)
        assertNotNull(secondResponse.accessToken)
        assertNotNull(secondResponse.refreshToken)
    }
}
