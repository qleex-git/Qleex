package com.qleex.auth.registration

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.users.enums.AuthProvider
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
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Unit tests for the core pending-token mechanism. Covers the contract that
 * `AuthService.findOrCreateUserOrPending` + `completePendingRegistration`
 * rely on.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RegistrationPendingTokenServiceTest {

    @Mock lateinit var repository: RegistrationPendingTokenRepository
    @Mock lateinit var auditService: AuditService

    private val now: Instant = Instant.parse("2026-05-23T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = ObjectMapper()

    private lateinit var service: RegistrationPendingTokenService

    @BeforeEach
    fun setUp() {
        service = RegistrationPendingTokenService(
            repository = repository,
            auditService = auditService,
            objectMapper = objectMapper,
            meterRegistry = meterRegistry,
            clock = clock,
            ttlSeconds = 600,
        )
        // Default repository behaviour — most tests mock the specific paths they
        // exercise, but issue() always calls deleteExpiredForIdentifier +
        // invalidateLiveForIdentifier; default them to no-op (0 affected rows).
        whenever(repository.deleteExpiredForIdentifier(any(), any(), any())).thenReturn(0)
        whenever(repository.invalidateLiveForIdentifier(any(), any(), any())).thenReturn(0)
        whenever(repository.save(any<RegistrationPendingToken>())).thenAnswer { it.arguments[0] }
    }

    // ── issue() ───────────────────────────────────────────────────────────

    @Test
    fun `issue mints 43-char base64url token + ttl seconds + persists hash-only row`() {
        val outcome = service.issue(AuthProvider.EMAIL, "user@example.com", AccountContext.CLIENT)

        assertEquals(43, outcome.rawToken.length, "Base64-url-no-pad of 32 bytes is 43 chars")
        assertTrue(outcome.rawToken.matches(Regex("[A-Za-z0-9_-]+")), "URL-safe base64 alphabet only")
        assertEquals(600L, outcome.expiresInSeconds)

        verify(repository).save(any<RegistrationPendingToken>())
        // Audit + counter — chain integrity guaranteed by REQUIRED transaction.
        verify(auditService).log(
            action = eq(AuditActions.REGISTRATION_PENDING_ISSUED),
            actorId = anyOrNull(),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = any(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(1.0, meterRegistry.counter("auth.registration.pending.issued", "provider", "EMAIL").count())
    }

    @Test
    fun `issue calls lazy purge for same identifier BEFORE invalidate-and-insert`() {
        whenever(repository.deleteExpiredForIdentifier(eq(AuthProvider.PHONE), eq("+79991234567"), any())).thenReturn(1)

        service.issue(AuthProvider.PHONE, "+79991234567", AccountContext.CLIENT)

        // Lazy purge is the defence-in-depth against scheduler drift — must fire
        // for every issue, even when scheduler is healthy.
        verify(repository).deleteExpiredForIdentifier(eq(AuthProvider.PHONE), eq("+79991234567"), any())
    }

    @Test
    fun `issue invalidates live unconsumed pending for same identifier (invalidate-on-reissue)`() {
        whenever(repository.invalidateLiveForIdentifier(eq(AuthProvider.EMAIL), eq("user@example.com"), any())).thenReturn(1)

        service.issue(AuthProvider.EMAIL, "user@example.com", AccountContext.CLIENT)

        verify(repository).invalidateLiveForIdentifier(eq(AuthProvider.EMAIL), eq("user@example.com"), any())
    }

    // ── consume() ─────────────────────────────────────────────────────────

    @Test
    fun `consume happy path returns ValidatedPending and marks consumed via compare-and-set`() {
        val rawToken = service.issue(AuthProvider.EMAIL, "u@example.com", AccountContext.CLIENT).rawToken
        val savedRowCaptor = org.mockito.kotlin.argumentCaptor<RegistrationPendingToken>()
        verify(repository).save(savedRowCaptor.capture())
        val savedRow = savedRowCaptor.firstValue.also { setIdReflective(it, UUID.randomUUID()) }

        whenever(repository.findByTokenHash(any())).thenReturn(savedRow)
        whenever(repository.markConsumed(eq(savedRow.id!!), any())).thenReturn(1)

        val validated = service.consume(rawToken)

        assertEquals(AuthProvider.EMAIL, validated.provider)
        assertEquals("u@example.com", validated.providerUserId)
        assertEquals(AccountContext.CLIENT, validated.accountContext)
    }

    @Test
    fun `consume throws REGISTRATION_PENDING_INVALID when token unknown`() {
        whenever(repository.findByTokenHash(any())).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.consume("nonexistent")
        }
        assertEquals(ErrorCode.REGISTRATION_PENDING_INVALID, ex.errorCode)
        assertEquals(1.0, meterRegistry.counter("auth.registration.pending.invalid", "reason", "unknown").count())
    }

    @Test
    fun `consume throws REGISTRATION_PENDING_INVALID when token already consumed (replay rejected)`() {
        val row = RegistrationPendingToken(
            tokenHash = "irrelevant",
            provider = AuthProvider.PHONE,
            providerUserId = "+79991234567",
            accountContext = AccountContext.CLIENT,
            expiresAt = now.plusSeconds(300),
            consumedAt = now.minusSeconds(10), // already consumed 10s ago
            createdAt = now.minusSeconds(60),
        )
        whenever(repository.findByTokenHash(any())).thenReturn(row)

        val ex = assertThrows(BusinessRuleException::class.java) { service.consume("any") }
        assertEquals(ErrorCode.REGISTRATION_PENDING_INVALID, ex.errorCode)
        assertEquals(1.0, meterRegistry.counter("auth.registration.pending.invalid", "reason", "replay").count())
        // Critical: no markConsumed call — preserves whatever state happened first.
        verify(repository, never()).markConsumed(any(), any())
    }

    @Test
    fun `consume throws REGISTRATION_PENDING_EXPIRED when past TTL`() {
        val row = RegistrationPendingToken(
            tokenHash = "irrelevant",
            provider = AuthProvider.EMAIL,
            providerUserId = "u@example.com",
            accountContext = AccountContext.CLIENT,
            expiresAt = now.minusSeconds(1), // expired 1s ago
            consumedAt = null,
            createdAt = now.minusSeconds(601),
        )
        whenever(repository.findByTokenHash(any())).thenReturn(row)

        val ex = assertThrows(BusinessRuleException::class.java) { service.consume("any") }
        assertEquals(ErrorCode.REGISTRATION_PENDING_EXPIRED, ex.errorCode)
        assertEquals(1.0, meterRegistry.counter("auth.registration.pending.invalid", "reason", "expired").count())
    }

    @Test
    fun `consume throws REGISTRATION_PENDING_INVALID when concurrent race loses (compare-and-set rowsAffected zero)`() {
        val rowId = UUID.randomUUID()
        val row = RegistrationPendingToken(
            tokenHash = "irrelevant",
            provider = AuthProvider.EMAIL,
            providerUserId = "u@example.com",
            accountContext = AccountContext.CLIENT,
            expiresAt = now.plusSeconds(300),
            consumedAt = null, // appears unconsumed when read
            createdAt = now.minusSeconds(60),
        ).also { setIdReflective(it, rowId) }

        whenever(repository.findByTokenHash(any())).thenReturn(row)
        // Race: another thread consumed between our read and our UPDATE.
        whenever(repository.markConsumed(eq(rowId), any())).thenReturn(0)

        val ex = assertThrows(BusinessRuleException::class.java) { service.consume("any") }
        assertEquals(ErrorCode.REGISTRATION_PENDING_INVALID, ex.errorCode)
        assertEquals(1.0, meterRegistry.counter("auth.registration.pending.invalid", "reason", "race_lost").count())
    }

    // ── maskIdentifier() — format pinned for V25 audit chain integrity ────

    @Test
    fun `maskIdentifier email format pinned (matches AuthService format)`() {
        // V25 hash chain hashes metadata::text. Format MUST match
        // `AuthService.maskIdentifier()` so an operator can correlate
        // OTP_REQUESTED rows (written by AuthService) with
        // REGISTRATION_PENDING_ISSUED rows (written here) by masked identifier.
        // If this test changes, MaskIdentifierImmutabilityTest must move with it.
        assertEquals("us***@ex***", service.maskIdentifier("user@example.com"))
        assertEquals("an***@b.***", service.maskIdentifier("anything@b.com"))  // b.com length 5 > 4 → 2-char prefix mask
        // Short-domain edge case: id.take(2) = "a@", domain length 3 ≤ 4 → "***".
        // Format follows AuthService verbatim: "a@" + "***@" + "***" = "a@***@***".
        // Unusual-looking but documented as the AuthService output for this input.
        assertEquals("a@***@***", service.maskIdentifier("a@b.c"))
    }

    @Test
    fun `maskIdentifier phone E_164 format pinned (matches AuthService format)`() {
        assertEquals("+7***", service.maskIdentifier("+79991234567"))
        assertEquals("+1***", service.maskIdentifier("+12025550001"))
    }

    @Test
    fun `maskIdentifier fallback format for non-phone non-email`() {
        // Matches AuthService.maskIdentifier else-branch.
        assertEquals("***", service.maskIdentifier("tg_user_12345"))
        assertEquals("***", service.maskIdentifier(""))
    }

    // ── helpers ───────────────────────────────────────────────────────────

    private fun setIdReflective(entity: RegistrationPendingToken, id: UUID) {
        val field = RegistrationPendingToken::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }
}
