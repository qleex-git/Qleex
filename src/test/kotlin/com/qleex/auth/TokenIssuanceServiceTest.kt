package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.consent.ConsentService
import com.qleex.security.JwtService
import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.RefreshTokenRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.security.authentication.BadCredentialsException
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Phase D follow-up — dedicated coverage for the C1.4 extraction.
 *
 * TokenIssuanceService owns the staff-blocked-providers gate that
 * prevents OAuth/Telegram/Phone identities from minting tokens for
 * staff roles (Stage 4 invariant). The init-block exhaustive
 * classification check enforces defaults-secure at startup.
 *
 * These tests pin the gate directly — AuthService delegate tests cover
 * the integration path; this class verifies the policy in isolation.
 */
@ExtendWith(MockitoExtension::class)
class TokenIssuanceServiceTest {

    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository
    @Mock lateinit var jwtService: JwtService
    @Mock lateinit var consentService: ConsentService
    @Mock lateinit var auditService: AuditService

    private lateinit var issuer: RefreshTokenIssuer
    private lateinit var service: TokenIssuanceService
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var clock: Clock

    @BeforeEach
    fun setUp() {
        clock = Clock.fixed(Instant.parse("2026-05-27T10:00:00Z"), ZoneId.of("UTC"))
        meterRegistry = SimpleMeterRegistry()
        issuer = RefreshTokenIssuer(
            refreshTokenRepository = refreshTokenRepository,
            clock = clock,
            refreshTokenExpiration = 2_592_000_000L,
        )
        service = TokenIssuanceService(
            issuer = issuer,
            jwtService = jwtService,
            consentService = consentService,
            auditService = auditService,
            objectMapper = ObjectMapper(),
            meterRegistry = meterRegistry,
        )
    }

    @Test
    fun `STAFF_BLOCKED_PROVIDERS covers PHONE GOOGLE APPLE TELEGRAM`() {
        val blocked = TokenIssuanceService.STAFF_BLOCKED_PROVIDERS
        assertTrue(AuthProvider.PHONE in blocked)
        assertTrue(AuthProvider.GOOGLE in blocked)
        assertTrue(AuthProvider.APPLE in blocked)
        assertTrue(AuthProvider.TELEGRAM in blocked)
    }

    @Test
    fun `STAFF_ALLOWED_PROVIDERS is empty and EMAIL is now BLOCKED (cleanup 2026-06)`() {
        // Staff have NO general-purpose provider: the only staff sign-in is the
        // dedicated password→email-OTP flow, which passes allowStaffEmail=true.
        assertTrue(TokenIssuanceService.STAFF_ALLOWED_PROVIDERS.isEmpty())
        assertTrue(AuthProvider.EMAIL in TokenIssuanceService.STAFF_BLOCKED_PROVIDERS)
    }

    @Test
    fun `BLOCKED + ALLOWED union covers every AuthProvider enum value (defaults-secure)`() {
        // If a future AuthProvider value lands without being classified, the
        // init-block in the service throws on construction. This test pins
        // the invariant outside that init-block so the failure is also
        // visible from a sanity-check sweep.
        val classified = TokenIssuanceService.STAFF_BLOCKED_PROVIDERS +
            TokenIssuanceService.STAFF_ALLOWED_PROVIDERS
        val unclassified = AuthProvider.values().toSet() - classified
        assertTrue(unclassified.isEmpty(),
            "new AuthProvider $unclassified must be added to BLOCKED or ALLOWED set")
    }

    @Test
    fun `staff role + PHONE provider rejected — STAFF_PHONE_LOGIN_BLOCKED + legacy phone counter`() {
        // Iter-4 review HIGH-1 regression sentinel. PHONE keeps its dedicated
        // action name + auth.phone.staff_blocked counter so the existing SIEM
        // rules + Grafana panels keyed on those names continue to fire. A
        // future refactor that collapses PHONE into the generic OAuth branch
        // would silently drop the phone-specific signal — this test catches it.
        val staffUser = testUser(role = com.qleex.users.enums.Role.ADMIN)

        assertThrows(BadCredentialsException::class.java) {
            service.generateTokens(staffUser, deviceId = "dev", provider = AuthProvider.PHONE)
        }

        verify(auditService).log(
            action = eq("STAFF_PHONE_LOGIN_BLOCKED"),
            actorId = eq(staffUser.id),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        val genericCounter = meterRegistry.find("auth.oauth.staff_blocked")
            .tag("role", "ADMIN")
            .tag("provider", "PHONE")
            .counter()
        assertNotNull(genericCounter)
        assertEquals(1.0, genericCounter!!.count())

        val phoneCounter = meterRegistry.find("auth.phone.staff_blocked")
            .tag("role", "ADMIN")
            .counter()
        assertNotNull(phoneCounter, "auth.phone.staff_blocked legacy counter must fire for PHONE")
        assertEquals(1.0, phoneCounter!!.count())

        verify(jwtService, never()).generateAccessToken(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `staff role + GOOGLE provider rejected — STAFF_OAUTH_LOGIN_BLOCKED audit + meter`() {
        val staffUser = testUser(role = com.qleex.users.enums.Role.ADMIN)

        assertThrows(BadCredentialsException::class.java) {
            service.generateTokens(staffUser, deviceId = "dev", provider = AuthProvider.GOOGLE)
        }

        verify(auditService).log(
            action = eq("STAFF_OAUTH_LOGIN_BLOCKED"),
            actorId = eq(staffUser.id),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        // Counter contract: auth.oauth.staff_blocked{role,provider}.
        val counter = meterRegistry.find("auth.oauth.staff_blocked")
            .tag("role", "ADMIN")
            .tag("provider", "GOOGLE")
            .counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())

        // PHONE-only counter must NOT fire for OAuth providers — keeps the
        // legacy `auth.phone.staff_blocked` Grafana panel scoped to phone.
        val phoneCounter = meterRegistry.find("auth.phone.staff_blocked").counter()
        assertEquals(null, phoneCounter)

        verify(jwtService, never()).generateAccessToken(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `staff role + EMAIL with allowStaffEmail — dedicated flow mints tokens`() {
        val staffUser = testUser(role = com.qleex.users.enums.Role.SUPPORT)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(staffUser), anyOrNull(), anyOrNull())).thenReturn("access-token")

        // Only the StaffAuthService password→OTP flow passes allowStaffEmail=true.
        val result = service.generateTokens(staffUser, deviceId = "dev", provider = AuthProvider.EMAIL, allowStaffEmail = true)

        assertEquals("access-token", result.accessToken)
        assertNotNull(result.refreshToken)
        verify(consentService).mergeOnLogin(eq("dev"), eq(staffUser.id!!))
    }

    @Test
    fun `REGRESSION — staff role + EMAIL WITHOUT bypass rejected (client-email staff bypass closed)`() {
        // The #1 historical bypass: a staff user signing in via the CLIENT
        // email-OTP verify path (which calls generateTokens with EMAIL and NO
        // allowStaffEmail) must now get NO tokens — same treatment as the OAuth
        // / phone / telegram providers. This is the security core of the cleanup.
        val staffUser = testUser(role = com.qleex.users.enums.Role.ADMIN)

        assertThrows(BadCredentialsException::class.java) {
            service.generateTokens(staffUser, deviceId = "dev", provider = AuthProvider.EMAIL)
        }

        verify(auditService).log(
            action = eq("STAFF_EMAIL_LOGIN_BLOCKED"),
            actorId = eq(staffUser.id),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        // PHONE-only counter must NOT fire for EMAIL.
        assertEquals(null, meterRegistry.find("auth.phone.staff_blocked").counter())
        verify(jwtService, never()).generateAccessToken(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `client role + EMAIL — happy path unaffected by the staff-email block`() {
        val clientUser = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(clientUser), anyOrNull(), anyOrNull())).thenReturn("at")

        val result = service.generateTokens(clientUser, deviceId = "dev", provider = AuthProvider.EMAIL)

        assertEquals("at", result.accessToken)
    }

    @Test
    fun `client role + GOOGLE provider — happy path (NOT staff-blocked)`() {
        // Sanity check: GOOGLE only blocked for STAFF roles, not clients.
        val clientUser = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(clientUser), anyOrNull(), anyOrNull())).thenReturn("at")

        val result = service.generateTokens(clientUser, deviceId = "dev", provider = AuthProvider.GOOGLE)

        assertEquals("at", result.accessToken)
        // No staff-blocked counter emitted.
        val counter = meterRegistry.find("auth.oauth.staff_blocked").counter()
        assertEquals(null, counter)
    }

    @Test
    fun `null deviceId — consent merge skipped (no anonymous link)`() {
        val user = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")

        service.generateTokens(user, deviceId = null, provider = AuthProvider.EMAIL)

        verify(consentService, never()).mergeOnLogin(any(), any())
    }

    @Test
    fun `isNewUser flag propagates to TokenResponseDto`() {
        val user = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")

        val newUserResult = service.generateTokens(user, "dev", AuthProvider.EMAIL, isNewUser = true)
        val existingResult = service.generateTokens(user, "dev", AuthProvider.EMAIL, isNewUser = false)

        assertEquals(true, newUserResult.isNewUser)
        assertEquals(false, existingResult.isNewUser)
    }
}
