package com.qleex.integration

import com.qleex.auth.AuthService
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.legal.LegalDocumentService
import com.qleex.legal.LegalRegistrationContext
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.users.repository.RefreshTokenRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.authentication.BadCredentialsException
import java.time.LocalDate
import java.util.UUID

class RefreshTokenRotationIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var authService: AuthService

    @Autowired
    lateinit var otpCodeService: OtpCodeService

    @Autowired
    lateinit var refreshTokenRepository: RefreshTokenRepository

    @Autowired
    lateinit var legalDocumentService: LegalDocumentService

    // Two-stage registration (2026-05-23): a NEW-user verify WITHOUT a legal
    // context returns a token-less `registration_pending` response. These tests
    // need a token-bearing session, so they take the NewCreated path by passing a
    // full legal-acceptance context — same as SplitConsentRegistrationIntegrationTest.
    private fun legalCtx() = LegalRegistrationContext(
        acceptedDocumentIds = fullLegalAcceptanceUuids(),
        ageDeclared = true,
        birthDate = LocalDate.of(1990, 1, 1),
    )

    private fun fullLegalAcceptanceUuids(): List<UUID> {
        val byType = legalDocumentService.getCurrentDocuments(locale = "ru").associateBy { it.type }
        return setOf(
            LegalDocumentType.TERMS,
            LegalDocumentType.PRIVACY,
            LegalDocumentType.PD_CONSENT,
            LegalDocumentType.AGE_DECLARATION,
        ).map { byType[it]?.id ?: error("Missing seeded legal doc for $it in test DB") }
    }

    @Test
    fun `refresh token rotation deletes old token and creates new one`() {
        // Generate and verify OTP to get initial tokens
        val phone = "+79990000001"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code), legalContext = legalCtx(),
        )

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
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code), legalContext = legalCtx(),
        )

        val oldRefreshToken = initialResponse.refreshToken!!

        // Rotate — old token is now invalid
        authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // Reusing old token should fail (leeway=0 in the test profile → instant reject)
        assertThrows<BadCredentialsException> {
            authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))
        }
    }

    @Test
    fun `reusing old refresh token after rotation invalidates all user sessions`() {
        val phone = "+79990000003"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code), legalContext = legalCtx(),
        )

        val oldRefreshToken = initialResponse.refreshToken!!

        // Rotate — old token is now marked as used in Redis
        authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))

        // Create a second session for the same (now existing) user — no consent needed.
        val code2 = otpCodeService.generate(phone, OtpType.PHONE).code
        authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code2))

        // 2 tokens in DB: one from rotation, one from second login
        assertEquals(2, refreshTokenRepository.findAll().size)

        // Reuse old token — should fail AND delete ALL tokens for this user.
        // (Test profile leeway=0 → reuse-detection revokes the family immediately.)
        assertThrows<BadCredentialsException> {
            authService.refresh(RefreshRequestDto(refreshToken = oldRefreshToken))
        }

        // All sessions invalidated
        assertEquals(0, refreshTokenRepository.findAll().size)
    }

    @Test
    fun `refresh with device mismatch is a soft signal — rotates, does not reject or revoke`() {
        // Device-binding was deliberately downgraded from a hard gate to a soft signal
        // (RefreshTokenService.refresh :185 — audit REFRESH_DEVICE_MISMATCH + the
        // auth_refresh_device_changed metric, NO BadCredentialsException, NO revoke).
        // A device id lives in script-writable storage, so a stolen cookie alone cannot
        // present the matching device — hard-revoking on mismatch instead logged out
        // legitimate users whose device id was cleared (private-mode, storage eviction).
        // This test pins the CURRENT contract; the old "throws + revokes" behaviour is gone.
        val phone = "+79990000004"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code, deviceId = "device-A"),
            legalContext = legalCtx(),
        )

        // Refresh from a different device: must SUCCEED (soft signal), not throw.
        val result = authService.refresh(
            RefreshRequestDto(
                refreshToken = initialResponse.refreshToken!!,
                deviceId = "device-B",
            ),
        )

        // Rotated, not revoked: a fresh pair is issued and exactly one RT remains.
        assertNotNull(result.accessToken)
        assertNotNull(result.refreshToken)
        assertNotEquals(initialResponse.refreshToken, result.refreshToken)
        assertEquals(1, refreshTokenRepository.findAll().size)

        // And the old token is now rotated out — reusing it is the terminal failure,
        // not the device change itself.
        assertThrows<BadCredentialsException> {
            authService.refresh(
                RefreshRequestDto(refreshToken = initialResponse.refreshToken!!, deviceId = "device-B"),
            )
        }
    }

    @Test
    fun `refresh with same device succeeds`() {
        val phone = "+79990000005"
        val code = otpCodeService.generate(phone, OtpType.PHONE).code
        val initialResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code, deviceId = "device-X"),
            legalContext = legalCtx(),
        )

        val result = authService.refresh(
            RefreshRequestDto(
                refreshToken = initialResponse.refreshToken!!,
                deviceId = "device-X",
            ),
        )

        assertNotNull(result.accessToken)
        assertNotNull(result.refreshToken)
        assertEquals(1, refreshTokenRepository.findAll().size)
    }

    @Test
    fun `verifyPhoneOtp creates new user first time and finds existing second time`() {
        val phone = "+79990000002"

        // First OTP — new user via the NewCreated path (legal context bundled).
        val code1 = otpCodeService.generate(phone, OtpType.PHONE).code
        val firstResponse = authService.verifyPhoneOtp(
            PhoneOtpVerifyDto(phone = phone, code = code1), legalContext = legalCtx(),
        )

        assertEquals(true, firstResponse.isNewUser)
        assertNotNull(firstResponse.accessToken)
        assertNotNull(firstResponse.refreshToken)

        // Second OTP — existing user, plain returning login (no consent).
        val code2 = otpCodeService.generate(phone, OtpType.PHONE).code
        val secondResponse = authService.verifyPhoneOtp(PhoneOtpVerifyDto(phone = phone, code = code2))

        assertEquals(false, secondResponse.isNewUser)
        assertNotNull(secondResponse.accessToken)
        assertNotNull(secondResponse.refreshToken)
    }
}
