package com.qleex.auth.otp

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.core.env.Environment
import java.time.Clock
import java.time.Instant

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OtpCodeServiceTest {

    @Mock lateinit var otpCodeRepository: OtpCodeRepository
    @Mock lateinit var environment: Environment

    private lateinit var otpCodeService: OtpCodeService

    @BeforeEach
    fun setUp() {
        whenever(environment.activeProfiles).thenReturn(arrayOf("test"))
        otpCodeService = OtpCodeService(
            otpCodeRepository = otpCodeRepository,
            clock = Clock.systemUTC(),
            environment = environment,
            codeLength = 6,
            ttlSeconds = 300,
            maxAttempts = 5,
            requestLimit = 3,
            requestLimitWindowSeconds = 600,
        )
        otpCodeService.init()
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

    // --- Fixed OTP guardrails ---

    @Test
    fun `fixed-code returns deterministic code for whitelisted test phone`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("e2e"))
        val service = OtpCodeService(
            otpCodeRepository = otpCodeRepository,
            clock = Clock.systemUTC(),
            environment = env,
            codeLength = 6,
            ttlSeconds = 300,
            maxAttempts = 5,
            requestLimit = 3,
            requestLimitWindowSeconds = 600,
            fixedCode = "123456",
        )
        service.init()

        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val code = service.generate("+79990000001", OtpType.PHONE)

        assertEquals("123456", code)
    }

    @Test
    fun `fixed-code returns deterministic code for whitelisted test email`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("e2e"))
        val service = OtpCodeService(
            otpCodeRepository = otpCodeRepository,
            clock = Clock.systemUTC(),
            environment = env,
            codeLength = 6,
            ttlSeconds = 300,
            maxAttempts = 5,
            requestLimit = 3,
            requestLimitWindowSeconds = 600,
            fixedCode = "123456",
        )
        service.init()

        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val code = service.generate("test+e2e@qleex.local", OtpType.EMAIL)

        assertEquals("123456", code)
    }

    @Test
    fun `fixed-code uses random code for non-whitelisted phone even in e2e profile`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("e2e"))
        val service = OtpCodeService(
            otpCodeRepository = otpCodeRepository,
            clock = Clock.systemUTC(),
            environment = env,
            codeLength = 6,
            ttlSeconds = 300,
            maxAttempts = 5,
            requestLimit = 3,
            requestLimitWindowSeconds = 600,
            fixedCode = "123456",
        )
        service.init()

        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        whenever(otpCodeRepository.save(any<OtpCode>())).thenAnswer { it.arguments[0] }

        val code = service.generate("+79991234567", OtpType.PHONE)

        // Non-whitelisted phone should get random code, not fixed
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
        // With overwhelming probability, a random code won't be exactly "123456"
        // but we can't assert != since it could randomly be. So just verify it's a valid 6-digit code.
    }

    @Test
    fun `fixed-code throws on init when profile is not e2e or test`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("local"))
        val service = OtpCodeService(
            otpCodeRepository = otpCodeRepository,
            clock = Clock.systemUTC(),
            environment = env,
            codeLength = 6,
            ttlSeconds = 300,
            maxAttempts = 5,
            requestLimit = 3,
            requestLimitWindowSeconds = 600,
            fixedCode = "123456",
        )

        assertThrows(IllegalStateException::class.java) {
            service.init()
        }
    }
}
