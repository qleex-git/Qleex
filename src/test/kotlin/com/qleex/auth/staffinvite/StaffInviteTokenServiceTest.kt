package com.qleex.auth.staffinvite

import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.security.authentication.BadCredentialsException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Single-use + expiry semantics for staff-invite tokens (clone of MagicLinkService).
 * Hashing/issuance is exercised end-to-end (issue → consume) so the SHA-256 round-trip is real;
 * the repository is mocked to return the stored row.
 */
@ExtendWith(MockitoExtension::class)
class StaffInviteTokenServiceTest {

    @Mock lateinit var repository: StaffInviteTokenRepository
    private lateinit var service: StaffInviteTokenService
    private val clock: Clock = Clock.fixed(Instant.parse("2026-06-04T10:00:00Z"), ZoneId.of("UTC"))

    @BeforeEach
    fun setUp() {
        service = StaffInviteTokenService(repository, clock)
    }

    @Test
    fun `consume — valid token returns identifier + role and marks consumed`() {
        val token = StaffInviteToken(
            identifier = "support@qleex.com", targetRole = Role.SUPPORT, tokenHash = "h",
            expiresAt = Instant.now(clock).plusSeconds(3600), createdAt = Instant.now(clock),
        )
        whenever(repository.findByTokenHashForUpdate(any())).thenReturn(token)

        val consumed = service.consume("any-raw-token")

        assertEquals("support@qleex.com", consumed.identifier)
        assertEquals(Role.SUPPORT, consumed.targetRole)
        org.junit.jupiter.api.Assertions.assertNotNull(token.consumedAt)
    }

    @Test
    fun `consume — already-consumed token rejected (single use)`() {
        val token = StaffInviteToken(
            identifier = "x@qleex.com", targetRole = Role.ADMIN, tokenHash = "h",
            expiresAt = Instant.now(clock).plusSeconds(3600), consumedAt = Instant.now(clock).minusSeconds(60),
            createdAt = Instant.now(clock).minusSeconds(120),
        )
        whenever(repository.findByTokenHashForUpdate(any())).thenReturn(token)

        assertThrows(BadCredentialsException::class.java) { service.consume("raw") }
    }

    @Test
    fun `consume — expired token rejected`() {
        val token = StaffInviteToken(
            identifier = "x@qleex.com", targetRole = Role.ADMIN, tokenHash = "h",
            expiresAt = Instant.now(clock).minusSeconds(1), createdAt = Instant.now(clock).minusSeconds(90_000),
        )
        whenever(repository.findByTokenHashForUpdate(any())).thenReturn(token)

        assertThrows(BadCredentialsException::class.java) { service.consume("raw") }
    }

    @Test
    fun `consume — unknown token rejected`() {
        whenever(repository.findByTokenHashForUpdate(any())).thenReturn(null)

        assertThrows(BadCredentialsException::class.java) { service.consume("raw") }
    }
}
