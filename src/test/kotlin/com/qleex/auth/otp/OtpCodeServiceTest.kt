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
import java.util.UUID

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

    private fun mockNoRecentOtp() {
        whenever(otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc(any(), any())).thenReturn(null)
    }

    @Test
    fun `generate creates 6-digit code and returns OtpIssue`() {
        mockNoRecentOtp()
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "+79991234567", type = OtpType.PHONE, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = otpCodeService.generate("+79991234567", OtpType.PHONE)

        assertEquals(6, issue.code.length)
        assertTrue(issue.code.all { it.isDigit() })
        assertNotNull(issue.otpId)
        assertNotNull(issue.expiresAt)
    }

    @Test
    fun `generate hashes code - not stored as plaintext`() {
        mockNoRecentOtp()
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "+79991234567", type = OtpType.PHONE, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = otpCodeService.generate("+79991234567", OtpType.PHONE)

        val savedCaptor = argumentCaptor<OtpCode>()
        verify(otpCodeRepository).save(savedCaptor.capture())

        assertNotEquals(issue.code, savedCaptor.firstValue.codeHash)
        assertTrue(savedCaptor.firstValue.codeHash.isNotBlank())
    }

    @Test
    fun `verify correct code returns true and sets verifiedAt`() {
        mockNoRecentOtp()
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "+79991234567", type = OtpType.PHONE, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = otpCodeService.generate("+79991234567", OtpType.PHONE)

        // Capture the saved OtpCode to get the hash
        val savedCaptor = argumentCaptor<OtpCode>()
        verify(otpCodeRepository).save(savedCaptor.capture())
        val capturedOtp = savedCaptor.firstValue

        // Mock the find for verify
        whenever(
            otpCodeRepository.findLatestUnverifiedForUpdate(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(capturedOtp)

        val result = otpCodeService.verify("+79991234567", OtpType.PHONE, issue.code)

        assertTrue(result)
        assertNotNull(capturedOtp.verifiedAt)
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
            createdAt = Instant.now(),
        )

        whenever(
            otpCodeRepository.findLatestUnverifiedForUpdate(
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
            createdAt = Instant.now(),
        )

        whenever(
            otpCodeRepository.findLatestUnverifiedForUpdate(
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
            createdAt = Instant.now(),
        )

        whenever(
            otpCodeRepository.findLatestUnverifiedForUpdate(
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
        whenever(
            otpCodeRepository.findLatestUnverifiedForUpdate(
                "+79991234567", OtpType.PHONE
            )
        ).thenReturn(null)

        val result = otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")

        assertFalse(result)
    }

    @Test
    fun `generate throws OTP_RATE_LIMITED when rate limit exceeded`() {
        mockNoRecentOtp()
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(3)

        val ex = assertThrows(BusinessRuleException::class.java) {
            otpCodeService.generate("+79991234567", OtpType.PHONE)
        }
        assertEquals(ErrorCode.OTP_RATE_LIMITED, ex.errorCode)
    }

    // --- Cooldown ---

    @Test
    fun `generate throws OTP_COOLDOWN when cooldown active`() {
        val recentOtp = OtpCode(
            identifier = "+79991234567",
            type = OtpType.PHONE,
            codeHash = "hash",
            maxAttempts = 5,
            expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now().minusSeconds(10), // 10 sec ago — within 60 sec cooldown
        )
        whenever(otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc("+79991234567", OtpType.PHONE))
            .thenReturn(recentOtp)

        val ex = assertThrows(BusinessRuleException::class.java) {
            otpCodeService.generate("+79991234567", OtpType.PHONE)
        }
        assertEquals(ErrorCode.OTP_COOLDOWN, ex.errorCode)
    }

    @Test
    fun `generate succeeds when cooldown expired`() {
        val oldOtp = OtpCode(
            identifier = "+79991234567",
            type = OtpType.PHONE,
            codeHash = "hash",
            maxAttempts = 5,
            expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now().minusSeconds(120), // 120 sec ago — cooldown (60s) expired
        )
        whenever(otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc("+79991234567", OtpType.PHONE))
            .thenReturn(oldOtp)
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "+79991234567", type = OtpType.PHONE, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = otpCodeService.generate("+79991234567", OtpType.PHONE)

        assertEquals(6, issue.code.length)
        assertNotNull(issue.otpId)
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

        whenever(otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc(any(), any())).thenReturn(null)
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "+79990000001", type = OtpType.PHONE, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = service.generate("+79990000001", OtpType.PHONE)

        assertEquals("123456", issue.code)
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

        whenever(otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc(any(), any())).thenReturn(null)
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "test+e2e@qleex.local", type = OtpType.EMAIL, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = service.generate("test+e2e@qleex.local", OtpType.EMAIL)

        assertEquals("123456", issue.code)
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

        whenever(otpCodeRepository.findFirstByIdentifierAndTypeOrderByCreatedAtDesc(any(), any())).thenReturn(null)
        whenever(otpCodeRepository.countByIdentifierAndTypeAndCreatedAtAfter(any(), any(), any())).thenReturn(0)
        val savedOtp = OtpCode(
            identifier = "+79991234567", type = OtpType.PHONE, codeHash = "hash",
            maxAttempts = 5, expiresAt = Instant.now().plusSeconds(300),
            createdAt = Instant.now(),
        ).apply {
            val idField = OtpCode::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        whenever(otpCodeRepository.save(any<OtpCode>())).thenReturn(savedOtp)

        val issue = service.generate("+79991234567", OtpType.PHONE)

        assertEquals(6, issue.code.length)
        assertTrue(issue.code.all { it.isDigit() })
    }

    @Test
    fun `fixed-code throws on init when profile is not e2e or test`() {
        val env = mock<Environment>()
        whenever(env.activeProfiles).thenReturn(arrayOf("prod"))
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
