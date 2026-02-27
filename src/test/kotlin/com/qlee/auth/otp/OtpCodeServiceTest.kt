package com.qlee.auth.otp

import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.response.ErrorCode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant

@ExtendWith(MockitoExtension::class)
class OtpCodeServiceTest {

    @Mock lateinit var otpCodeRepository: OtpCodeRepository

    private lateinit var otpCodeService: OtpCodeService

    @BeforeEach
    fun setUp() {
        otpCodeService = OtpCodeService(
            otpCodeRepository = otpCodeRepository,
            codeLength = 6,
            ttlSeconds = 300,
            maxAttempts = 5,
            requestLimit = 3,
            requestLimitWindowSeconds = 600,
        )
    }

    @Test
    fun `generate creates 6-digit code`() {
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val code = otpCodeService.generate("+79991234567", OtpType.PHONE)

        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
    }

    @Test
    fun `generate hashes code - not stored as plaintext`() {
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val code = otpCodeService.generate("+79991234567", OtpType.PHONE)

        val savedOtp = argumentCaptor<OtpCode>()
        verify(otpCodeRepository).save(savedOtp.capture())

        assertNotEquals(code, savedOtp.firstValue.codeHash)
        assertTrue(savedOtp.firstValue.codeHash.isNotBlank())
    }

    @Test
    fun `verify correct code returns true and sets verifiedAt`() {
        // First generate to get the hash
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val code = otpCodeService.generate("+79991234567", OtpType.PHONE)

        // Capture the saved OtpCode to get the hash
        val savedCaptor = argumentCaptor<OtpCode>()
        verify(otpCodeRepository).save(savedCaptor.capture())
        val savedOtp = savedCaptor.firstValue

        // Mock the find for verify
        whenever(
            otpCodeRepository.findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(savedOtp)

        val result = otpCodeService.verify("+79991234567", OtpType.PHONE, code)

        assertTrue(result)
        assertNotNull(savedOtp.verifiedAt)
    }

    @Test
    fun `verify wrong code returns false and increments attempts`() {
        val otpCode = OtpCode(
            identifier = "+79991234567",
            type = OtpType.PHONE,
            codeHash = "some-hash",
            attempts = 0,
            maxAttempts = 5,
            expiresAt = Instant.now().plusSeconds(300),
        )

        whenever(
            otpCodeRepository.findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(otpCode)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val result = otpCodeService.verify("+79991234567", OtpType.PHONE, "000000")

        assertFalse(result)
        assertEquals(1, otpCode.attempts)
    }

    @Test
    fun `verify expired code throws OTP_EXPIRED`() {
        val otpCode = OtpCode(
            identifier = "+79991234567",
            type = OtpType.PHONE,
            codeHash = "some-hash",
            expiresAt = Instant.now().minusSeconds(60),
        )

        whenever(
            otpCodeRepository.findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(otpCode)

        val ex = assertThrows(BusinessRuleException::class.java) {
            otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")
        }
        assertEquals(ErrorCode.OTP_EXPIRED, ex.errorCode)
    }

    @Test
    fun `verify max attempts exceeded throws OTP_MAX_ATTEMPTS`() {
        val otpCode = OtpCode(
            identifier = "+79991234567",
            type = OtpType.PHONE,
            codeHash = "some-hash",
            attempts = 5,
            maxAttempts = 5,
            expiresAt = Instant.now().plusSeconds(300),
        )

        whenever(
            otpCodeRepository.findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(otpCode)

        val ex = assertThrows(BusinessRuleException::class.java) {
            otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")
        }
        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
    }

    @Test
    fun `verify already-verified code returns false (not found)`() {
        // Already verified codes have verifiedAt set, so findFirst...VerifiedAtIsNull won't find them
        whenever(
            otpCodeRepository.findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(null)

        val result = otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")

        assertFalse(result)
    }

    @Test
    fun `generate throws OTP_RATE_LIMITED when rate limit exceeded`() {
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(3)

        val ex = assertThrows(BusinessRuleException::class.java) {
            otpCodeService.generate("+79991234567", OtpType.PHONE)
        }
        assertEquals(ErrorCode.OTP_RATE_LIMITED, ex.errorCode)
    }
}
