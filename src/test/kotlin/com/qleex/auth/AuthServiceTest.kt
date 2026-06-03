package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpIssue
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.DeliveryResult
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.transport.OtpEmailService
import com.qleex.security.JwtService
import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.security.authentication.BadCredentialsException
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AuthServiceTest {

    @Mock lateinit var consentService: com.qleex.consent.ConsentService

    @Mock lateinit var otpCodeService: OtpCodeService

    @Mock lateinit var phoneCodeDeliveryService: PhoneCodeDeliveryService

    @Mock lateinit var otpEmailService: OtpEmailService

    @Mock lateinit var lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var jwtService: JwtService

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository

    @Mock lateinit var refreshTokenReuseService: RefreshTokenReuseService

    @Mock lateinit var accessTokenBlocklistService: AccessTokenBlocklistService

    @Mock lateinit var passwordEncoder: org.springframework.security.crypto.password.PasswordEncoder

    @Mock lateinit var legalGateService: com.qleex.legal.LegalGateService
    @Mock lateinit var legalDocumentRepository: com.qleex.legal.repository.LegalDocumentRepository

    @Mock lateinit var legalDocumentService: com.qleex.legal.LegalDocumentService

    private lateinit var authService: AuthService

    private lateinit var meterRegistry: SimpleMeterRegistry
    private val refreshTokenExpiration = 2_592_000_000L
    private val staffAuthProperties = StaffAuthProperties()

    /**
     * Test helper: minimal valid `RegistrationDataDto` for new-user-creation tests.
     * Mocked LegalGateService no-ops `assertAcceptanceComplete` (Mockito default returns
     * empty list, no throw), and LegalDocumentService.recordAcceptance returns empty
     * list — these tests don't exercise the real gate, just the integration plumbing.
     */
    private fun registrationData() = com.qleex.auth.dto.RegistrationDataDto(
        acceptances = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()),
        ageDeclared = true,
    )

    /**
     * Builds a [com.qleex.legal.LegalRegistrationContext] from the test
     * `RegistrationDataDto` — equivalent to what AuthController.buildLegalContext does.
     */
    private fun legalContextWithRequest(reg: com.qleex.auth.dto.RegistrationDataDto) =
        com.qleex.legal.LegalRegistrationContext(
            acceptedDocumentIds = reg.acceptances ?: emptyList(),
            ageDeclared = reg.ageDeclared ?: false,
            gender = reg.gender,
            birthDate = reg.birthDate,
            request = null,
        )

    private fun legalContext() = registrationData()

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        authService = AuthService(
            consentService,
            otpCodeService,
            phoneCodeDeliveryService,
            otpEmailService,
            lifecycleEmailService,
            auditService,
            jwtService,
            ObjectMapper(),
            userRepository,
            userAuthIdentityRepository,
            refreshTokenRepository,
            refreshTokenReuseService,
            accessTokenBlocklistService,
            passwordEncoder,
            staffAuthProperties,
            com.qleex.common.config.AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            meterRegistry,
            java.time.Clock.systemUTC(),
            legalGateService,
            legalDocumentService,
            legalDocumentRepository,
            refreshTokenExpiration,
        )
    }

    @Test
    fun `requestPhoneOtp generates code and sends via delivery service`() {
        val otpId = UUID.randomUUID()
        whenever(otpCodeService.generate("+79991234567", OtpType.PHONE))
            .thenReturn(OtpIssue(otpId, "123456", Instant.now().plusSeconds(300)))
        whenever(phoneCodeDeliveryService.send(eq("+79991234567"), eq("123456"), eq(DeliveryChannel.TELEGRAM), eq(otpId)))
            .thenReturn(DeliveryResult(DeliveryChannel.TELEGRAM, "req-123"))

        val result = authService.requestPhoneOtp("+79991234567")

        verify(otpCodeService).generate("+79991234567", OtpType.PHONE)
        verify(phoneCodeDeliveryService).send(eq("+79991234567"), eq("123456"), eq(DeliveryChannel.TELEGRAM), eq(otpId))
        assertEquals(DeliveryChannel.TELEGRAM, result.deliveryChannel)
        assertEquals(60, result.cooldownSeconds)
        assertEquals(300, result.expiresInSeconds)
    }

    @Test
    fun `requestPhoneOtp with SMS channel sends via SMS`() {
        val otpId = UUID.randomUUID()
        whenever(otpCodeService.generate("+79991234567", OtpType.PHONE))
            .thenReturn(OtpIssue(otpId, "123456", Instant.now().plusSeconds(300)))
        whenever(phoneCodeDeliveryService.send(eq("+79991234567"), eq("123456"), eq(DeliveryChannel.SMS), eq(otpId)))
            .thenReturn(DeliveryResult(DeliveryChannel.SMS))

        val result = authService.requestPhoneOtp("+79991234567", DeliveryChannel.SMS)

        assertEquals(DeliveryChannel.SMS, result.deliveryChannel)
    }

    /**
     * PR-10 wire-up assertion. Pin that verifyPhoneOtp publishes the
     * NewDeviceLoginEvent — a future refactor that drops the
     * `notifyNewDeviceLoginIfApplicable(user, deviceId)` call would otherwise
     * leave the new-device security email silently dead while every other
     * test in the suite stays green.
     *
     * Uses a captured mock ApplicationEventPublisher injected via a fresh
     * AuthService instance (the @BeforeEach setUp uses positional construction
     * that defaults the publisher to null).
     */
    @Test
    fun `verifyPhoneOtp publishes NewDeviceLoginEvent — security wire-up regression guard`() {
        val publisher: org.springframework.context.ApplicationEventPublisher = org.mockito.kotlin.mock()
        val ipResolver: com.qleex.security.ClientIpResolver = org.mockito.kotlin.mock()
        val notifierWiredAuthService = AuthService(
            consentService, otpCodeService, phoneCodeDeliveryService, otpEmailService,
            lifecycleEmailService, auditService, jwtService, ObjectMapper(),
            userRepository, userAuthIdentityRepository, refreshTokenRepository,
            refreshTokenReuseService, accessTokenBlocklistService, passwordEncoder,
            staffAuthProperties,
            com.qleex.common.config.AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            meterRegistry, java.time.Clock.systemUTC(),
            legalGateService, legalDocumentService, legalDocumentRepository,
            refreshTokenExpiration,
            otpCooldownSeconds = 60, otpTtlSeconds = 300,
            applicationEventPublisher = publisher,
            clientIpResolver = ipResolver,
        )

        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79991234567", verified = true)
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456", deviceId = "device-1")

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(identity)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        notifierWiredAuthService.verifyPhoneOtp(dto)

        // Capture the event so the test pins the deviceId pass-through too.
        // Without RequestContextHolder set up in test, clientIp/userAgent/geonameHeader
        // will be null — that's the correct off-thread behaviour the notifier
        // gracefully handles.
        val captor = org.mockito.kotlin.argumentCaptor<com.qleex.notifications.email.NewDeviceLoginEvent>()
        verify(publisher).publishEvent(captor.capture())
        assertEquals("device-1", captor.firstValue.deviceId)
        assertEquals(user, captor.firstValue.user)
    }

    @Test
    fun `verifyPhoneOtp returns tokens for existing user`() {
        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79991234567", verified = true)
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456", deviceId = "device1")

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(identity)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyPhoneOtp(dto)

        assertEquals("access-token", result.accessToken)
        assertNotNull(result.refreshToken)
        assertEquals(false, result.isNewUser)
        assertEquals(1.0, meterRegistry.counter("auth.logins", "provider", "PHONE").count())
    }

    @Test
    fun `verifyPhoneOtp creates new user when not found`() {
        // Registration must include legalContext (Guardrail 1) — assertAcceptanceComplete
        // is mocked to no-op via the @Mock default (returns empty list, no throw).
        val regCtx = legalContextWithRequest(legalContext())
        val dto = PhoneOtpVerifyDto(
            phone = "+79991234567",
            code = "123456",
            registrationData = registrationData(),
        )
        val newUser = testUser()

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenReturn(newUser)
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(newUser), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyPhoneOtp(dto, AccountContext.CLIENT, regCtx)

        assertEquals("access-token", result.accessToken)
        assertEquals(true, result.isNewUser)
        verify(userRepository, atLeastOnce()).save(any<User>())
    }

    @Test
    fun `verifyPhoneOtp throws when new user attempts registration without legalContext (Guardrail 1)`() {
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456")
        val newUser = testUser()

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenReturn(newUser)
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        // No legalContext → BusinessRuleException — guardrail enforced.
        assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            authService.verifyPhoneOtp(dto, AccountContext.CLIENT, null)
        }
    }

    @Test
    fun `verifyPhoneOtp throws on invalid OTP`() {
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "000000")
        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "000000")).thenReturn(false)

        assertThrows(BadCredentialsException::class.java) {
            authService.verifyPhoneOtp(dto)
        }
    }

    @Test
    fun `verifyPhoneOtp rejects existing staff user with generic 401 (phone-OTP is client+master only)`() {
        // Staff (ADMIN/SUPPORT/FINANCE/SUPER_ADMIN) must never log in via phone-OTP
        // even if they happen to have a PHONE identity linked. The controller-level
        // staff-subdomain check ([PhoneAuthFeatureFlag.require(host)]) already
        // rejects requests originating from admin.*/support.*; this is the
        // defense-in-depth check at the service layer against host-spoofing or
        // a staff account with a phone identity reused on the client surface.
        val adminUser = testUser(role = com.qleex.users.enums.Role.ADMIN)
        val identity = UserAuthIdentity(user = adminUser, provider = AuthProvider.PHONE, providerUserId = "+79991234567", verified = true)
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456", deviceId = "device1")

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(identity)

        val ex = assertThrows(BadCredentialsException::class.java) {
            authService.verifyPhoneOtp(dto)
        }
        assertEquals("Authentication failed", ex.message, "Must use generic 401 message — no role enumeration")

        // Forensic trail still fires. Use captor (not partial matchers) since
        // AuditService.log has 8 nullable params with defaults — Mockito can't
        // mix named matchers with positional defaults.
        val actionCaptor = argumentCaptor<String>()
        verify(auditService, atLeastOnce()).log(
            action = actionCaptor.capture(),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertTrue(
            actionCaptor.allValues.contains("STAFF_PHONE_LOGIN_BLOCKED"),
            "Expected a STAFF_PHONE_LOGIN_BLOCKED audit row for the blocked admin",
        )
        assertEquals(1.0, meterRegistry.counter("auth.phone.staff_blocked", "role", "ADMIN").count())

        // Critical: no tokens generated, no refresh token persisted.
        verify(jwtService, never()).generateAccessToken(any<User>(), anyOrNull())
        verify(refreshTokenRepository, never()).save(any<RefreshToken>())
    }

    @Test
    fun `generateTokens blocks staff role for GOOGLE provider (Stage 4 — closes staff-OAuth-as-login bypass)`() {
        // Stage 4 hardening: extending the existing PHONE staff-block to also
        // reject GOOGLE / APPLE / TELEGRAM. Without this, a staff account with
        // a Google identity attached (via legacy data, migration bug, or race
        // against the IdentityManagementService.rejectIfStaff guard) could
        // log in via POST /auth/google and bypass the staff-OTP-only restriction.
        val adminUser = testUser(role = com.qleex.users.enums.Role.ADMIN)

        val ex = assertThrows(BadCredentialsException::class.java) {
            authService.generateTokens(adminUser, "device1", AuthProvider.GOOGLE)
        }
        assertEquals("Authentication failed", ex.message, "Generic 401 — no provider/role enumeration")

        val actionCaptor = argumentCaptor<String>()
        verify(auditService, atLeastOnce()).log(
            action = actionCaptor.capture(),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertTrue(
            actionCaptor.allValues.contains("STAFF_OAUTH_LOGIN_BLOCKED"),
            "Expected STAFF_OAUTH_LOGIN_BLOCKED audit row for staff blocked from GOOGLE",
        )
        assertEquals(
            1.0,
            meterRegistry.counter("auth.oauth.staff_blocked", "role", "ADMIN", "provider", "GOOGLE").count(),
        )
        // Critical: no tokens minted, no refresh token persisted.
        verify(jwtService, never()).generateAccessToken(any<User>(), anyOrNull())
        verify(refreshTokenRepository, never()).save(any<RefreshToken>())
    }

    @Test
    fun `generateTokens blocks staff role for APPLE provider`() {
        val adminUser = testUser(role = com.qleex.users.enums.Role.SUPPORT)
        assertThrows(BadCredentialsException::class.java) {
            authService.generateTokens(adminUser, "device1", AuthProvider.APPLE)
        }
        assertEquals(
            1.0,
            meterRegistry.counter("auth.oauth.staff_blocked", "role", "SUPPORT", "provider", "APPLE").count(),
        )
    }

    @Test
    fun `generateTokens blocks staff role for TELEGRAM provider`() {
        val financeUser = testUser(role = com.qleex.users.enums.Role.FINANCE)
        assertThrows(BadCredentialsException::class.java) {
            authService.generateTokens(financeUser, "device1", AuthProvider.TELEGRAM)
        }
        assertEquals(
            1.0,
            meterRegistry.counter("auth.oauth.staff_blocked", "role", "FINANCE", "provider", "TELEGRAM").count(),
        )
    }

    @Test
    fun `generateTokens allows CLIENT role for GOOGLE provider (control case)`() {
        // Sanity: clients can still log in via Google — the staff gate isn't
        // over-blocking.
        val clientUser = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(clientUser), anyOrNull())).thenReturn("access-token")

        val tokens = authService.generateTokens(clientUser, "device1", AuthProvider.GOOGLE)
        assertEquals("access-token", tokens.accessToken)
    }

    @Test
    fun `generateTokens allows staff role for EMAIL provider (staff login path)`() {
        // Staff CAN use EMAIL — that's the canonical staff-OTP / staff-password path.
        // EMAIL is intentionally NOT in STAFF_BLOCKED_PROVIDERS.
        val adminUser = testUser(role = com.qleex.users.enums.Role.ADMIN)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(adminUser), anyOrNull())).thenReturn("access-token")

        val tokens = authService.generateTokens(adminUser, "device1", AuthProvider.EMAIL)
        assertEquals("access-token", tokens.accessToken)
    }

    @Test
    fun `verifyPhoneOtp allows existing CLIENT user (control case for staff-role gate)`() {
        // Sanity: CLIENT role still authenticates normally — confirms the staff
        // gate above isn't accidentally over-blocking.
        val user = testUser(role = com.qleex.users.enums.Role.CLIENT)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79991234567", verified = true)
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456", deviceId = "device1")

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(identity)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyPhoneOtp(dto)
        assertEquals("access-token", result.accessToken)
        assertEquals(0.0, meterRegistry.counter("auth.phone.staff_blocked", "role", "CLIENT").count())
    }

    @Test
    fun `requestEmailOtp generates code and sends email`() {
        whenever(otpCodeService.generate("user@example.com", OtpType.EMAIL))
            .thenReturn(OtpIssue(UUID.randomUUID(), "654321", Instant.now().plusSeconds(300)))

        authService.requestEmailOtp("user@example.com")

        verify(otpCodeService).generate("user@example.com", OtpType.EMAIL)
        verify(otpEmailService).sendCode(
            to = eq("user@example.com"),
            code = eq("654321"),
            locale = any(),
            staff = eq(false),
            staffAudience = anyOrNull(),
        )
        assertEquals(1.0, meterRegistry.counter("otp.requests", "type", "EMAIL").count())
    }

    @Test
    fun `verifyEmailOtp returns tokens for existing user`() {
        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.EMAIL, providerUserId = "user@example.com", verified = true)
        val dto = EmailOtpVerifyDto(email = "user@example.com", code = "654321")

        whenever(otpCodeService.verify("user@example.com", OtpType.EMAIL, "654321")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.EMAIL, "user@example.com", AccountContext.CLIENT)).thenReturn(identity)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyEmailOtp(dto)

        assertEquals("access-token", result.accessToken)
        assertEquals(false, result.isNewUser)
        assertEquals(1.0, meterRegistry.counter("auth.logins", "provider", "EMAIL").count())
    }

    @Test
    fun `verifyEmailOtp throws on invalid OTP`() {
        val dto = EmailOtpVerifyDto(email = "user@example.com", code = "000000")
        whenever(otpCodeService.verify("user@example.com", OtpType.EMAIL, "000000")).thenReturn(false)

        assertThrows(BadCredentialsException::class.java) {
            authService.verifyEmailOtp(dto)
        }
    }

    @Test
    fun `refresh returns new tokens for valid refresh token`() {
        val user = testUser()
        val refreshToken = RefreshToken(
            user = user,
            tokenHash = "some-hash",
            deviceId = "device1",
            expiresAt = Instant.now().plusSeconds(3600),
            createdAt = Instant.now(),
        )

        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(refreshToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("new-access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val dto = RefreshRequestDto(refreshToken = "raw-refresh-token", deviceId = "device1")
        val result = authService.refresh(dto)

        assertEquals("new-access-token", result.accessToken)
        assertNotNull(result.refreshToken)
        verify(refreshTokenRepository).delete(refreshToken)
    }

    @Test
    fun `refresh throws on invalid refresh token`() {
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)

        assertThrows(BadCredentialsException::class.java) {
            authService.refresh(RefreshRequestDto(refreshToken = "invalid"))
        }
    }

    @Test
    fun `refresh throws on expired refresh token`() {
        val user = testUser()
        val expiredToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            expiresAt = Instant.now().minusSeconds(3600),
            createdAt = Instant.now(),
        )

        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(expiredToken)

        assertThrows(BadCredentialsException::class.java) {
            authService.refresh(RefreshRequestDto(refreshToken = "expired-token"))
        }
        verify(refreshTokenRepository).delete(expiredToken)
    }

    @Test
    fun `refresh throws on device mismatch`() {
        val user = testUser()
        val refreshToken = RefreshToken(
            user = user,
            tokenHash = "some-hash",
            deviceId = "device1",
            expiresAt = Instant.now().plusSeconds(3600),
            createdAt = Instant.now(),
        )

        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(refreshToken)

        val dto = RefreshRequestDto(refreshToken = "raw-token", deviceId = "device2")
        assertThrows(BadCredentialsException::class.java) {
            authService.refresh(dto)
        }
        verify(refreshTokenRepository).delete(refreshToken)
    }

    @Test
    fun `refresh detects reuse and deletes all user tokens`() {
        val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)
        whenever(refreshTokenReuseService.checkReuse(any())).thenReturn(userId)

        assertThrows(BadCredentialsException::class.java) {
            authService.refresh(RefreshRequestDto(refreshToken = "reused-token"))
        }
        verify(refreshTokenRepository).deleteAllByUserId(userId)
    }

    @Test
    fun `refresh marks old token as used on successful rotation`() {
        val user = testUser()
        val refreshToken = RefreshToken(
            user = user,
            tokenHash = "some-hash",
            deviceId = "device1",
            expiresAt = Instant.now().plusSeconds(3600),
            createdAt = Instant.now(),
        )

        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(refreshToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("new-access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        authService.refresh(RefreshRequestDto(refreshToken = "raw-refresh-token", deviceId = "device1"))

        verify(refreshTokenReuseService).markAsUsed(any(), eq(user.id!!))
    }

    @Test
    fun `generateRawToken returns non-empty base64 string`() {
        val token = authService.generateRawToken()
        assertNotNull(token)
        assertTrue(token.isNotBlank())
    }

    @Test
    fun `generateRawToken produces unique tokens`() {
        val tokens = (1..100).map { authService.generateRawToken() }.toSet()
        assertEquals(100, tokens.size)
    }

    // --- Parallel accounts (I25-A0) ---

    @Test
    fun `findOrCreateUser context CLIENT creates CLIENT user with CLIENT role`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        val (user, isNew) = authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)

        assertTrue(isNew)
        assertEquals(com.qleex.users.enums.Role.CLIENT, user.role)
        assertEquals(AccountContext.CLIENT, user.accountContext)
    }

    @Test
    fun `findOrCreateUser context MASTER creates MASTER user with MASTER role`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.MASTER
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        val (user, isNew) = authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.MASTER)

        assertTrue(isNew)
        assertEquals(com.qleex.users.enums.Role.MASTER, user.role)
        assertEquals(AccountContext.MASTER, user.accountContext)
    }

    @Test
    fun `same phone two contexts creates two separate users`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT
        )).thenReturn(null)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.MASTER
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        val (clientUser, _) = authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)
        val (masterUser, _) = authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.MASTER)

        assertEquals(com.qleex.users.enums.Role.CLIENT, clientUser.role)
        assertEquals(com.qleex.users.enums.Role.MASTER, masterUser.role)
        assertEquals(AccountContext.CLIENT, clientUser.accountContext)
        assertEquals(AccountContext.MASTER, masterUser.accountContext)
    }

    @Test
    fun `existing user same context reuses user`() {
        val existingUser = testUser()
        val identity = UserAuthIdentity(user = existingUser, provider = AuthProvider.PHONE,
            providerUserId = "+79991234567", verified = true, accountContext = AccountContext.CLIENT)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT
        )).thenReturn(identity)

        val (user, isNew) = authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)

        assertFalse(isNew)
        assertEquals(existingUser, user)
        verify(userRepository, never()).save(any<User>())
    }

    @Test
    fun `existing user other context creates new user`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.MASTER
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        val (masterUser, isNew) = authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.MASTER)

        assertTrue(isNew)
        assertEquals(com.qleex.users.enums.Role.MASTER, masterUser.role)
        assertEquals(AccountContext.MASTER, masterUser.accountContext)
    }

    @Test
    fun `verifyPhoneOtp passes context to findOrCreateUser`() {
        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456", registrationData = registrationData())
        val user = testUser(accountContext = AccountContext.MASTER, role = com.qleex.users.enums.Role.MASTER)

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.MASTER
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenReturn(user)
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyPhoneOtp(dto, AccountContext.MASTER, legalContextWithRequest(legalContext()))

        assertEquals("access-token", result.accessToken)
        assertEquals(true, result.isNewUser)
    }

    @Test
    fun `verifyEmailOtp passes context to findOrCreateUser`() {
        val dto = EmailOtpVerifyDto(email = "user@example.com", code = "654321", registrationData = registrationData())
        val user = testUser(accountContext = AccountContext.MASTER, role = com.qleex.users.enums.Role.MASTER)

        whenever(otpCodeService.verify("user@example.com", OtpType.EMAIL, "654321")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.EMAIL, "user@example.com", AccountContext.MASTER
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenReturn(user)
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyEmailOtp(dto, AccountContext.MASTER, legalContextWithRequest(legalContext()))

        assertEquals("access-token", result.accessToken)
        assertEquals(true, result.isNewUser)
    }

    @Test
    fun `findOrCreateUser sets accountContext on identity`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, "+79991234567", AccountContext.MASTER
        )).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        authService.findOrCreateUser(AuthProvider.PHONE, "+79991234567", AccountContext.MASTER)

        verify(userAuthIdentityRepository).save(argThat<UserAuthIdentity> {
            accountContext == AccountContext.MASTER
        })
    }

    // --- Phone normalization in verify ---

    @Test
    fun `verifyPhoneOtp normalizes phone before verification`() {
        val dto = PhoneOtpVerifyDto(phone = "8 999 123 45 67", code = "123456")
        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79991234567", verified = true)

        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)).thenReturn(identity)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyPhoneOtp(dto)

        assertEquals("access-token", result.accessToken)
        verify(otpCodeService).verify("+79991234567", OtpType.PHONE, "123456")
    }

    @Test
    fun `verifyEmailOtp normalizes email before verification`() {
        val dto = EmailOtpVerifyDto(email = "  User@Example.COM  ", code = "654321")
        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.EMAIL, providerUserId = "user@example.com", verified = true)

        whenever(otpCodeService.verify("user@example.com", OtpType.EMAIL, "654321")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.EMAIL, "user@example.com", AccountContext.CLIENT)).thenReturn(identity)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyEmailOtp(dto)

        assertEquals("access-token", result.accessToken)
        verify(otpCodeService).verify("user@example.com", OtpType.EMAIL, "654321")
    }

    // --- Staff password login ---

    private fun staffUser(
        id: UUID = UUID.fromString("00000000-0000-0000-0000-000000000002"),
        role: com.qleex.users.enums.Role = com.qleex.users.enums.Role.ADMIN,
        passwordHash: String? = "hashed-password",
        failedLoginAttempts: Int = 0,
        lockedUntil: Instant? = null,
    ): User = testUser(id = id, role = role).apply {
        this.passwordHash = passwordHash
        this.failedLoginAttempts = failedLoginAttempts
        this.lockedUntil = lockedUntil
    }

    private fun staffIdentity(user: User, email: String = "admin@qleex.com") =
        UserAuthIdentity(user = user, provider = AuthProvider.EMAIL, providerUserId = email, verified = true)

    @Test
    fun `staffLogin success returns tokens and resets counters`() {
        val user = staffUser(failedLoginAttempts = 2)
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("correct-pw", "hashed-password")).thenReturn(true)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("staff-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        val result = authService.staffLogin("admin@qleex.com", "correct-pw", "dev1")

        assertEquals("staff-token", result.accessToken)
        assertEquals(0, user.failedLoginAttempts)
        assertNull(user.lockedUntil)
        verify(userRepository).save(user)
    }

    @Test
    fun `staffLogin wrong password increments attempts`() {
        val user = staffUser()
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("wrong-pw", "hashed-password")).thenReturn(false)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "wrong-pw", null)
        }
        assertEquals(1, user.failedLoginAttempts)
    }

    @Test
    fun `staffLogin account not found returns generic error`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "unknown@qleex.com")).thenReturn(null)

        val ex = assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("unknown@qleex.com", "any", null)
        }
        assertEquals("Invalid email or password", ex.message)
    }

    @Test
    fun `staffLogin no password set returns generic error`() {
        val user = staffUser(passwordHash = null)
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "any", null)
        }
    }

    @Test
    fun `staffLogin non-staff role returns generic error`() {
        val user = staffUser(role = com.qleex.users.enums.Role.CLIENT)
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("correct-pw", "hashed-password")).thenReturn(true)

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "correct-pw", null)
        }
    }

    @Test
    fun `staffLogin lockout threshold triggers lock and sends lockout email (PR-31 §9-4)`() {
        val user = staffUser(failedLoginAttempts = 4) // one more will reach 5 (default max)
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("wrong", "hashed-password")).thenReturn(false)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "wrong", null)
        }
        assertEquals(5, user.failedLoginAttempts)
        assertNotNull(user.lockedUntil)
        assertTrue(user.lockedUntil!!.isAfter(Instant.now()))
        // Email must fire exactly once on the transition into locked state.
        verify(lifecycleEmailService).sendAccountLocked(
            eq("admin@qleex.com"),
            any(),
            eq(user.lockedUntil!!),
            eq("https://qleex.com/auth/recover"),
            anyOrNull(),
        )
    }

    @Test
    fun `staffLogin below threshold does NOT send lockout email`() {
        // Failed attempt 3 of 5 — lock is not yet armed, no email should fire.
        val user = staffUser(failedLoginAttempts = 2)
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("wrong", "hashed-password")).thenReturn(false)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "wrong", null)
        }
        assertEquals(3, user.failedLoginAttempts)
        assertNull(user.lockedUntil)
        verify(lifecycleEmailService, never()).sendAccountLocked(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `staffLogin email send failure does not break the lockout flow`() {
        // Postbox blip must not roll back the account lock — credential safety
        // dominates email-best-effort. Plan §9.4 + PR-31 review-fix posture.
        val user = staffUser(failedLoginAttempts = 4)
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("wrong", "hashed-password")).thenReturn(false)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(lifecycleEmailService.sendAccountLocked(any(), any(), any(), any(), anyOrNull()))
            .thenThrow(RuntimeException("postbox down"))

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "wrong", null)
        }
        assertEquals(5, user.failedLoginAttempts)
        assertNotNull(user.lockedUntil) // lock still applied despite email failure
    }

    @Test
    fun `staffLogin locked account returns generic error`() {
        val user = staffUser(lockedUntil = Instant.now().plusSeconds(1800))
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)

        assertThrows(BadCredentialsException::class.java) {
            authService.staffLogin("admin@qleex.com", "any", null)
        }
        // password check should NOT be called for locked account
        verify(passwordEncoder, never()).matches(any(), any())
    }

    @Test
    fun `staffLogin expired lockout proceeds normally`() {
        val user = staffUser(lockedUntil = Instant.now().minusSeconds(1))
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(passwordEncoder.matches("correct-pw", "hashed-password")).thenReturn(true)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("staff-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        val result = authService.staffLogin("admin@qleex.com", "correct-pw", null)

        assertEquals("staff-token", result.accessToken)
    }

    // --- Staff email OTP login ---

    @Test
    fun `staffEmailOtpLogin success returns tokens`() {
        val user = staffUser()
        val identity = staffIdentity(user)

        whenever(otpCodeService.verify("admin@qleex.com", OtpType.EMAIL_STAFF, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("otp-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        val result = authService.staffEmailOtpLogin("admin@qleex.com", "123456", null)

        assertEquals("otp-token", result.accessToken)
        assertEquals(0, user.failedLoginAttempts)
    }

    @Test
    fun `staffEmailOtpLogin bad OTP throws`() {
        val user = staffUser()
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(otpCodeService.verify("admin@qleex.com", OtpType.EMAIL_STAFF, "000000")).thenReturn(false)

        assertThrows(BadCredentialsException::class.java) {
            authService.staffEmailOtpLogin("admin@qleex.com", "000000", null)
        }
    }

    @Test
    fun `staffEmailOtpLogin non-staff throws`() {
        val user = staffUser(role = com.qleex.users.enums.Role.CLIENT)
        val identity = staffIdentity(user)

        whenever(otpCodeService.verify("admin@qleex.com", OtpType.EMAIL_STAFF, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)

        assertThrows(BadCredentialsException::class.java) {
            authService.staffEmailOtpLogin("admin@qleex.com", "123456", null)
        }
    }

    @Test
    fun `staffEmailOtpLogin locked account throws AND consumes OTP (no replay after lockout expires)`() {
        // 2026-05-24 security fix: previously the locked-path skipped OTP
        // consumption, so a code obtained out-of-band could be replayed once
        // the lockout window expired — undoing the lockout's purpose. The
        // OTP MUST be consumed, matching the not-found / blocked-status
        // branches above (timing parity + replay safety).
        val user = staffUser(lockedUntil = Instant.now().plusSeconds(1800))
        val identity = staffIdentity(user)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)

        assertThrows(BadCredentialsException::class.java) {
            authService.staffEmailOtpLogin("admin@qleex.com", "123456", null)
        }
        verify(otpCodeService).verify(eq("admin@qleex.com"), eq(OtpType.EMAIL_STAFF), eq("123456"))
    }

    @Test
    fun `staffEmailOtpLogin success resets lockout`() {
        val user = staffUser(failedLoginAttempts = 3, lockedUntil = Instant.now().minusSeconds(1))
        val identity = staffIdentity(user)

        whenever(otpCodeService.verify("admin@qleex.com", OtpType.EMAIL_STAFF, "123456")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, "admin@qleex.com")).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(user.id!!)).thenReturn(user)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull())).thenReturn("otp-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        authService.staffEmailOtpLogin("admin@qleex.com", "123456", null)

        assertEquals(0, user.failedLoginAttempts)
        assertNull(user.lockedUntil)
    }

    // --- Set staff password ---

    @Test
    fun `setStaffPassword success`() {
        val user = staffUser()

        whenever(userRepository.findById(user.id!!)).thenReturn(Optional.of(user))
        whenever(passwordEncoder.encode("newPassword123!")).thenReturn("new-hash")
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        authService.setStaffPassword(user.id!!, "newPassword123!")

        assertEquals("new-hash", user.passwordHash)
        assertNotNull(user.passwordChangedAt)
        assertEquals(0, user.failedLoginAttempts)
        assertNull(user.lockedUntil)
    }

    @Test
    fun `setStaffPassword non-staff throws BusinessRuleException`() {
        val user = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(userRepository.findById(user.id!!)).thenReturn(Optional.of(user))

        assertThrows(BusinessRuleException::class.java) {
            authService.setStaffPassword(user.id!!, "newpassword123")
        }
    }

    @Test
    fun `setStaffPassword user not found throws NotFoundException`() {
        val id = UUID.randomUUID()
        whenever(userRepository.findById(id)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            authService.setStaffPassword(id, "newpassword123")
        }
    }

    @Test
    fun `setStaffPassword too short throws BusinessRuleException`() {
        val user = staffUser()
        whenever(userRepository.findById(user.id!!)).thenReturn(Optional.of(user))

        assertThrows(BusinessRuleException::class.java) {
            authService.setStaffPassword(user.id!!, "short")
        }
    }
}
