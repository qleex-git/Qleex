package com.qleex.auth.identity

import com.nimbusds.jwt.JWTClaimsSet
import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.oauth.AppleOAuthService
import com.qleex.auth.oauth.GoogleOAuthService
import com.qleex.auth.oauth.OAuthProperties
import com.qleex.auth.oauth.OAuthProviderDisabledException
import com.qleex.bot.BotContext
import com.qleex.bot.TelegramBotProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.email.SuspiciousActivitySignals
import com.qleex.testUser
import com.qleex.users.entity.TelegramLinkToken
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.authentication.BadCredentialsException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Behavioural tests for [IdentityManagementService]. Mirror of
 * PhoneManagementServiceTest structure — focus on the rejection paths
 * that matter for security (replay defence, race safety, staff guard,
 * ≥1-remaining), plus the suspicious-pattern + burst detectors.
 */
class IdentityManagementServiceTest {

    private val now: Instant = Instant.parse("2026-05-26T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val identityRepo: UserAuthIdentityRepository = mock()
    private val linkTokenRepo: TelegramLinkTokenRepository = mock()
    private val auditService: AuditService = mock()
    private val googleOAuthService: GoogleOAuthService = mock()
    private val appleOAuthService: AppleOAuthService = mock()
    private val oAuthProperties = OAuthProperties(
        google = OAuthProperties.ProviderProperties(enabled = true, clientId = "client-id", jwksUri = "https://example.test/google/jwks"),
        apple = OAuthProperties.ProviderProperties(enabled = true, clientId = "apple-id", jwksUri = "https://example.test/apple/jwks"),
    )
    private val managementProperties = IdentityManagementProperties(
        enabled = true,
        telegramLinkTtlSeconds = 600,
        connectNonceTtlSeconds = 300,
        disconnectBurstThreshold = 3,
        disconnectBurstWindowMinutes = 10,
    )
    private val telegramBotProperties = TelegramBotProperties(
        clientBot = TelegramBotProperties.BotConfig(token = "x", username = "QleexBot"),
        masterBot = TelegramBotProperties.BotConfig(token = "y", username = "QleexProBot"),
    )
    private val connectNonceService: ConnectNonceService = mock()
    private val suspiciousActivitySignals: SuspiciousActivitySignals = mock()
    private lateinit var meterRegistry: SimpleMeterRegistry

    private lateinit var service: IdentityManagementService

    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val user = testUser(id = userId)

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        service = IdentityManagementService(
            identityRepo, linkTokenRepo, auditService,
            googleOAuthService, appleOAuthService, oAuthProperties,
            managementProperties, telegramBotProperties, connectNonceService,
            suspiciousActivitySignals, clock, meterRegistry,
        )
    }

    private fun identity(
        provider: AuthProvider,
        sub: String,
        verified: Boolean = true,
        ctx: AccountContext = AccountContext.CLIENT,
    ) = UserAuthIdentity(
        user = user,
        provider = provider,
        providerUserId = sub,
        verified = verified,
        accountContext = ctx,
    )

    private fun googleClaims(sub: String) =
        JWTClaimsSet.Builder().subject(sub).build()

    // ── list ───────────────────────────────────────────────────────────────────

    @Test
    fun `listIdentities — EMAIL and PHONE rows have canDisconnect=false (use dedicated surface)`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(
                identity(AuthProvider.EMAIL, "a@b.com"),
                identity(AuthProvider.PHONE, "+79991234567"),
                identity(AuthProvider.GOOGLE, "g-sub-1234"),
            ),
        )
        val resp = service.listIdentities(user)
        val emailRow = resp.identities.first { it.provider == AuthProvider.EMAIL }
        val phoneRow = resp.identities.first { it.provider == AuthProvider.PHONE }
        val googleRow = resp.identities.first { it.provider == AuthProvider.GOOGLE }
        assertFalse(emailRow.canDisconnect)
        assertEquals("USE_DEDICATED_SURFACE", emailRow.cannotDisconnectReason)
        assertFalse(phoneRow.canDisconnect)
        assertTrue(googleRow.canDisconnect) // 3 verified → safe to drop one
        assertEquals("g•••1234", googleRow.maskedSubject)
    }

    @Test
    fun `listIdentities — last-remaining identity has canDisconnect=false`() {
        // Only one verified identity → disconnect would orphan the account.
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(identity(AuthProvider.GOOGLE, "g-sub-9999")),
        )
        val resp = service.listIdentities(user)
        val row = resp.identities.single()
        assertFalse(row.canDisconnect)
        assertEquals("LAST_REMAINING", row.cannotDisconnectReason)
    }

    // ── connect Google ─────────────────────────────────────────────────────────

    @Test
    fun `connectGoogle happy — nonce consumed, identity saved, audit fires`() {
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-12345"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.GOOGLE, "sub-12345", AccountContext.CLIENT,
            ),
        ).thenReturn(null)
        whenever(identityRepo.saveAndFlush(any<UserAuthIdentity>()))
            .thenAnswer { it.arguments[0] }

        val result = service.connectGoogle(user, "idt", "n1")

        assertEquals(AuthProvider.GOOGLE, result.provider)
        assertEquals("g•••2345", result.maskedSubject)
        val captor = argumentCaptor<UserAuthIdentity>()
        verify(identityRepo).saveAndFlush(captor.capture())
        assertEquals("sub-12345", captor.firstValue.providerUserId)
        assertTrue(captor.firstValue.verified)
        assertEquals(
            1.0,
            meterRegistry.counter("identity.management.action", "action", "connect_google", "result", "success").count(),
        )
    }

    @Test
    fun `connectGoogle missing nonce → IDENTITY_NONCE_INVALID`() {
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.connectGoogle(user, "idt", "n1")
        }
        assertEquals(ErrorCode.IDENTITY_NONCE_INVALID, ex.errorCode)
        // Critical: verifyIdToken NOT called when nonce missing — avoids
        // expensive JWKS verification on a request we'll reject anyway.
        verify(googleOAuthService, never()).verifyIdToken(org.mockito.kotlin.any<String>(), org.mockito.kotlin.anyOrNull<String>())
        verify(identityRepo, never()).saveAndFlush(any<UserAuthIdentity>())
    }

    @Test
    fun `connectGoogle bad id_token — BadCredentials propagates`() {
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("bad-token", "n1"))
            .thenThrow(BadCredentialsException("Authentication failed"))

        assertThrows(BadCredentialsException::class.java) {
            service.connectGoogle(user, "bad-token", "n1")
        }
        // Tampered counter — distinct tag from rejected user-input errors.
        assertEquals(
            1.0,
            meterRegistry.counter("identity.management.action", "action", "connect_google", "result", "tampered").count(),
        )
    }

    @Test
    fun `connectGoogle idempotent when same user already has same provider+sub`() {
        val existing = identity(AuthProvider.GOOGLE, "sub-12345")
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-12345"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(listOf(existing))

        val result = service.connectGoogle(user, "idt", "n1")

        assertEquals(AuthProvider.GOOGLE, result.provider)
        // Did NOT save a duplicate — idempotent path returns the existing summary.
        verify(identityRepo, never()).saveAndFlush(any<UserAuthIdentity>())
    }

    @Test
    fun `connectGoogle user has Google with DIFFERENT sub → IDENTITY_ALREADY_CONNECTED`() {
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-NEW"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(identity(AuthProvider.GOOGLE, "sub-OLD")),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.connectGoogle(user, "idt", "n1")
        }
        assertEquals(ErrorCode.IDENTITY_ALREADY_CONNECTED, ex.errorCode)
    }

    @Test
    fun `connectGoogle sub bound to ANOTHER user → IDENTITY_ALREADY_BOUND`() {
        val otherUser = testUser(id = UUID.randomUUID())
        val takenByOther = UserAuthIdentity(
            user = otherUser, provider = AuthProvider.GOOGLE,
            providerUserId = "sub-99999", verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-99999"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.GOOGLE, "sub-99999", AccountContext.CLIENT,
            ),
        ).thenReturn(takenByOther)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.connectGoogle(user, "idt", "n1")
        }
        assertEquals(ErrorCode.IDENTITY_ALREADY_BOUND, ex.errorCode)
    }

    @Test
    fun `connectGoogle race — DataIntegrityViolation translates to IDENTITY_ALREADY_BOUND`() {
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-9999"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()),
        ).thenReturn(null)
        whenever(identityRepo.saveAndFlush(any<UserAuthIdentity>()))
            .thenThrow(DataIntegrityViolationException("uq_identity violation"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.connectGoogle(user, "idt", "n1")
        }
        assertEquals(ErrorCode.IDENTITY_ALREADY_BOUND, ex.errorCode)
    }

    @Test
    fun `connectGoogle provider disabled → OAuthProviderDisabledException`() {
        val disabledProps = oAuthProperties.copy(
            google = OAuthProperties.ProviderProperties(enabled = false, clientId = "client-id"),
        )
        val disabledService = IdentityManagementService(
            identityRepo, linkTokenRepo, auditService,
            googleOAuthService, appleOAuthService, disabledProps,
            managementProperties, telegramBotProperties, connectNonceService,
            suspiciousActivitySignals, clock, meterRegistry,
        )

        assertThrows(OAuthProviderDisabledException::class.java) {
            disabledService.connectGoogle(user, "idt", "n1")
        }
        // Critical: nonce NOT consumed for disabled provider (don't burn
        // single-use marker on a request we can't fulfil).
        verify(connectNonceService, never()).consume(any(), any())
    }

    @Test
    fun `connectGoogle staff role → IDENTITY_STAFF_BLOCKED, no DB or nonce consume`() {
        val adminUser = testUser(id = UUID.randomUUID(), role = Role.ADMIN)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.connectGoogle(adminUser, "idt", "n1")
        }
        assertEquals(ErrorCode.IDENTITY_STAFF_BLOCKED, ex.errorCode)
        verify(connectNonceService, never()).consume(any(), any())
        verify(googleOAuthService, never()).verifyIdToken(org.mockito.kotlin.any<String>(), org.mockito.kotlin.anyOrNull<String>())
        verify(identityRepo, never()).saveAndFlush(any<UserAuthIdentity>())
        assertEquals(
            1.0,
            meterRegistry.counter("identity.management.staff_blocked", "role", "ADMIN", "provider", "GOOGLE").count(),
        )
    }

    // ── connect Apple (symmetric — one happy + one staff) ─────────────────────

    @Test
    fun `connectApple happy — uses Apple verifier`() {
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(appleOAuthService.verifyIdToken("idt-apple", "n1")).thenReturn(googleClaims("apple-sub-1234"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.APPLE, "apple-sub-1234", AccountContext.CLIENT,
            ),
        ).thenReturn(null)
        whenever(identityRepo.saveAndFlush(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        val result = service.connectApple(user, "idt-apple", "n1")

        assertEquals(AuthProvider.APPLE, result.provider)
        verify(appleOAuthService).verifyIdToken("idt-apple", "n1")
        verify(googleOAuthService, never()).verifyIdToken(org.mockito.kotlin.any<String>(), org.mockito.kotlin.anyOrNull<String>())
    }

    // ── Telegram link issue ────────────────────────────────────────────────────

    @Test
    fun `requestTelegramLink happy — issues new token + returns deeplink`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            linkTokenRepo.findFirstByUserIdAndUsedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(userId, now),
        ).thenReturn(null)
        whenever(linkTokenRepo.save(any<TelegramLinkToken>())).thenAnswer { it.arguments[0] }

        val intent = service.requestTelegramLink(user, BotContext.CLIENT)

        assertTrue(intent.linkToken.isNotBlank())
        assertTrue(intent.deepLink.startsWith("https://t.me/QleexBot?start=link_"))
        assertEquals(600L, intent.expiresInSeconds)
    }

    @Test
    fun `requestTelegramLink reuses existing un-consumed token within TTL (idempotent)`() {
        val existingToken = TelegramLinkToken(
            user = user,
            token = "existing-xyz",
            expiresAt = now.plusSeconds(400),
            createdAt = now.minusSeconds(200),
        )
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            linkTokenRepo.findFirstByUserIdAndUsedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(userId, now),
        ).thenReturn(existingToken)

        val intent = service.requestTelegramLink(user, BotContext.CLIENT)

        assertEquals("existing-xyz", intent.linkToken)
        assertTrue(intent.deepLink.endsWith("start=link_existing-xyz"))
        // No new token persisted on reuse path.
        verify(linkTokenRepo, never()).save(any<TelegramLinkToken>())
    }

    @Test
    fun `requestTelegramLink already-linked user → IDENTITY_ALREADY_CONNECTED`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(identity(AuthProvider.TELEGRAM, "12345")),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestTelegramLink(user, BotContext.CLIENT)
        }
        assertEquals(ErrorCode.IDENTITY_ALREADY_CONNECTED, ex.errorCode)
    }

    @Test
    fun `requestTelegramLink staff role → IDENTITY_STAFF_BLOCKED`() {
        val supportUser = testUser(id = UUID.randomUUID(), role = Role.SUPPORT)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestTelegramLink(supportUser, BotContext.CLIENT)
        }
        assertEquals(ErrorCode.IDENTITY_STAFF_BLOCKED, ex.errorCode)
        verify(linkTokenRepo, never()).save(any<TelegramLinkToken>())
    }

    // ── Telegram confirm (bot callback path) ───────────────────────────────────

    @Test
    fun `confirmTelegramLink happy — creates verified TELEGRAM identity + returns true`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.TELEGRAM, "9876543", AccountContext.CLIENT,
            ),
        ).thenReturn(null)
        whenever(identityRepo.saveAndFlush(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        val created = service.confirmTelegramLink(user, 9876543L)
        assertTrue(created)
        verify(identityRepo).saveAndFlush(any<UserAuthIdentity>())
    }

    @Test
    fun `confirmTelegramLink already-linked-same-sub → returns false (idempotent)`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(identity(AuthProvider.TELEGRAM, "9876543")),
        )

        val created = service.confirmTelegramLink(user, 9876543L)
        assertFalse(created)
        verify(identityRepo, never()).saveAndFlush(any<UserAuthIdentity>())
    }

    @Test
    fun `confirmTelegramLink sub bound to ANOTHER user → audit REJECTED + returns false`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        val otherUser = testUser(id = UUID.randomUUID())
        val taken = UserAuthIdentity(
            user = otherUser, provider = AuthProvider.TELEGRAM,
            providerUserId = "9876543", verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.TELEGRAM, "9876543", AccountContext.CLIENT,
            ),
        ).thenReturn(taken)

        val created = service.confirmTelegramLink(user, 9876543L)
        assertFalse(created)
        verify(identityRepo, never()).saveAndFlush(any<UserAuthIdentity>())
        // Audit fires with REJECTED action.
        val actionCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = actionCaptor.capture(),
            actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(),
            entityId = org.mockito.kotlin.anyOrNull(),
            metadata = org.mockito.kotlin.anyOrNull(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
        assertEquals("IDENTITY_CONNECT_REJECTED", actionCaptor.firstValue)
    }

    // ── disconnect ─────────────────────────────────────────────────────────────

    @Test
    fun `disconnect happy — removes identity row`() {
        val google = identity(AuthProvider.GOOGLE, "sub-1234")
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(
                identity(AuthProvider.EMAIL, "a@b.com"),
                google,
            ),
        )

        service.disconnect(user, AuthProvider.GOOGLE)
        verify(identityRepo).delete(google)
    }

    @Test
    fun `disconnect EMAIL → IDENTITY_USE_DEDICATED_SURFACE`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.disconnect(user, AuthProvider.EMAIL)
        }
        assertEquals(ErrorCode.IDENTITY_USE_DEDICATED_SURFACE, ex.errorCode)
        verify(identityRepo, never()).delete(any<UserAuthIdentity>())
    }

    @Test
    fun `disconnect PHONE → IDENTITY_USE_DEDICATED_SURFACE`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.disconnect(user, AuthProvider.PHONE)
        }
        assertEquals(ErrorCode.IDENTITY_USE_DEDICATED_SURFACE, ex.errorCode)
    }

    @Test
    fun `disconnect last-remaining identity → IDENTITY_LAST_REMAINING`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(identity(AuthProvider.GOOGLE, "only-one")),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.disconnect(user, AuthProvider.GOOGLE)
        }
        assertEquals(ErrorCode.IDENTITY_LAST_REMAINING, ex.errorCode)
        verify(identityRepo, never()).delete(any<UserAuthIdentity>())
    }

    @Test
    fun `disconnect not-connected provider → IDENTITY_NOT_FOUND`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(
                identity(AuthProvider.EMAIL, "a@b.com"),
                identity(AuthProvider.GOOGLE, "g-sub"),
            ),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.disconnect(user, AuthProvider.APPLE) // Apple not present
        }
        assertEquals(ErrorCode.IDENTITY_NOT_FOUND, ex.errorCode)
    }

    @Test
    fun `disconnect burst detector fires at threshold — SUSPICIOUS_IDENTITY_DISCONNECT_BURST audit + counter`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(
                identity(AuthProvider.EMAIL, "a@b.com"),
                identity(AuthProvider.GOOGLE, "g-sub"),
            ),
        )
        // Mock returns 3 = threshold. Service emits the burst audit.
        whenever(suspiciousActivitySignals.disconnectBurstCount(eq(userId), any())).thenReturn(3L)
        // Stage 4 review K-H2 — burst audit fires "once per window" via
        // tryMarkBurstAlertFired SETNX. Test stubs it true to assert the
        // audit + counter fire on first threshold crossing.
        whenever(suspiciousActivitySignals.tryMarkBurstAlertFired(eq(userId), any())).thenReturn(true)

        service.disconnect(user, AuthProvider.GOOGLE)

        val actionCaptor = argumentCaptor<String>()
        verify(auditService, org.mockito.kotlin.atLeastOnce()).log(
            action = actionCaptor.capture(),
            actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(),
            entityId = org.mockito.kotlin.anyOrNull(),
            metadata = org.mockito.kotlin.anyOrNull(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
        assertTrue(actionCaptor.allValues.contains("SUSPICIOUS_IDENTITY_DISCONNECT_BURST"))
        assertEquals(
            1.0,
            meterRegistry.counter("identity.suspicious_pattern", "pattern", "disconnect_burst").count(),
        )
    }

    @Test
    fun `disconnect burst detector — already-fired marker suppresses subsequent audits (K-H2)`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(
            listOf(
                identity(AuthProvider.EMAIL, "a@b.com"),
                identity(AuthProvider.GOOGLE, "g-sub"),
            ),
        )
        whenever(suspiciousActivitySignals.disconnectBurstCount(eq(userId), any())).thenReturn(5L) // well above threshold
        // tryMarkBurstAlertFired returns false → marker already set → audit suppressed.
        whenever(suspiciousActivitySignals.tryMarkBurstAlertFired(eq(userId), any())).thenReturn(false)

        service.disconnect(user, AuthProvider.GOOGLE)

        // Burst counter NOT incremented (audit suppressed via marker check).
        assertEquals(
            0.0,
            meterRegistry.counter("identity.suspicious_pattern", "pattern", "disconnect_burst").count(),
        )
    }

    // ── suspicious detectors on connect ────────────────────────────────────────

    @Test
    fun `connectGoogle within 5min of password change → SUSPICIOUS_IDENTITY_CONNECT_AFTER_PASSWORD audit + counter`() {
        user.passwordChangedAt = now.minusSeconds(3 * 60) // 3 min ago
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-1234"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()),
        ).thenReturn(null)
        whenever(identityRepo.saveAndFlush(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        service.connectGoogle(user, "idt", "n1")

        val actionCaptor = argumentCaptor<String>()
        verify(auditService, org.mockito.kotlin.atLeastOnce()).log(
            action = actionCaptor.capture(),
            actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(),
            entityId = org.mockito.kotlin.anyOrNull(),
            metadata = org.mockito.kotlin.anyOrNull(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
        // Both rows fire — suspicious BEFORE the regular IDENTITY_CONNECTED.
        assertTrue(actionCaptor.allValues.contains("SUSPICIOUS_IDENTITY_CONNECT_AFTER_PASSWORD"))
        assertTrue(actionCaptor.allValues.contains("IDENTITY_CONNECTED"))
        assertEquals(
            1.0,
            meterRegistry.counter("identity.suspicious_pattern", "pattern", "identity_connect_after_password").count(),
        )
    }

    @Test
    fun `connectGoogle within 10min of new-device login → SUSPICIOUS_IDENTITY_CONNECT_AFTER_DEVICE_CHANGE`() {
        whenever(suspiciousActivitySignals.lastNewDeviceLoginAt(userId))
            .thenReturn(now.minusSeconds(5 * 60))
        whenever(connectNonceService.consume(userId, "n1")).thenReturn(true)
        whenever(googleOAuthService.verifyIdToken("idt", "n1")).thenReturn(googleClaims("sub-1234"))
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(
            identityRepo.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()),
        ).thenReturn(null)
        whenever(identityRepo.saveAndFlush(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }

        service.connectGoogle(user, "idt", "n1")

        assertEquals(
            1.0,
            meterRegistry.counter("identity.suspicious_pattern", "pattern", "identity_connect_after_device_change").count(),
        )
    }
}
