package com.qleex.auth.mfa

import com.qleex.audit.AuditService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import com.yubico.webauthn.RelyingParty
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.authentication.BadCredentialsException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Optional
import java.util.UUID

/** Recovery-code + credential-removal logic (the WebAuthn ceremony itself is covered e2e). */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StaffMfaServiceTest {

    @Mock lateinit var credentials: WebAuthnCredentialRepository
    @Mock lateinit var recovery: StaffRecoveryCodeRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository
    @Mock lateinit var lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService
    @Mock lateinit var auditService: AuditService

    private val rp: RelyingParty = mock()
    private val redis: StringRedisTemplate = mock()
    private val appUrlProperties = com.qleex.common.config.AppUrlProperties()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-06-04T10:00:00Z"), ZoneId.of("UTC"))
    private lateinit var service: StaffMfaService
    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")

    @BeforeEach
    fun setUp() {
        service = StaffMfaService(
            rp, credentials, recovery, userRepository, userAuthIdentityRepository,
            lifecycleEmailService, appUrlProperties, redis,
            WebAuthnProperties(), auditService, SimpleMeterRegistry(), clock,
        )
    }

    @Test
    fun `generateRecoveryCodes — replaces old, returns 10 distinct codes, stores 10 hashes`() {
        val codes = service.generateRecoveryCodes(userId)

        assertEquals(10, codes.size)
        assertEquals(10, codes.toSet().size) // all distinct
        verify(recovery).deleteAllByUserId(userId)
        verify(recovery, times(10)).save(any())
    }

    @Test
    fun `consumeRecoveryCode — valid unused code marks used and returns true`() {
        val row = StaffRecoveryCode(userId = userId, codeHash = "h", usedAt = null, createdAt = Instant.now(clock))
        whenever(recovery.findByCodeHash(any())).thenReturn(row)

        assertTrue(service.consumeRecoveryCode(userId, "aaaa-bbbb"))
        org.junit.jupiter.api.Assertions.assertNotNull(row.usedAt)
        verify(recovery).save(row)
    }

    @Test
    fun `consumeRecoveryCode — already-used code rejected`() {
        val row = StaffRecoveryCode(userId = userId, codeHash = "h", usedAt = Instant.now(clock), createdAt = Instant.now(clock))
        whenever(recovery.findByCodeHash(any())).thenReturn(row)
        assertFalse(service.consumeRecoveryCode(userId, "aaaa-bbbb"))
    }

    @Test
    fun `consumeRecoveryCode — code belonging to another user rejected`() {
        val row = StaffRecoveryCode(userId = UUID.randomUUID(), codeHash = "h", usedAt = null, createdAt = Instant.now(clock))
        whenever(recovery.findByCodeHash(any())).thenReturn(row)
        assertFalse(service.consumeRecoveryCode(userId, "aaaa-bbbb"))
    }

    @Test
    fun `consumeRecoveryCode — unknown code rejected`() {
        whenever(recovery.findByCodeHash(any())).thenReturn(null)
        assertFalse(service.consumeRecoveryCode(userId, "nope"))
    }

    @Test
    fun `removeCredential — last passkey removed sets must-reenroll and returns true`() {
        val id = UUID.randomUUID()
        whenever(credentials.deleteByIdAndUserId(id, userId)).thenReturn(1)
        whenever(credentials.countByUserId(userId)).thenReturn(0L)
        val user = testUser(id = userId, role = Role.ADMIN)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))

        assertTrue(service.removeCredential(userId, id))
        assertTrue(user.mustReenrollMfa)
    }

    @Test
    fun `removeCredential — not the last passkey returns false, no re-enroll`() {
        val id = UUID.randomUUID()
        whenever(credentials.deleteByIdAndUserId(id, userId)).thenReturn(1)
        whenever(credentials.countByUserId(userId)).thenReturn(2L)

        assertFalse(service.removeCredential(userId, id))
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `removeCredential — unknown credential throws`() {
        val id = UUID.randomUUID()
        whenever(credentials.deleteByIdAndUserId(id, userId)).thenReturn(0)
        assertThrows(BadCredentialsException::class.java) { service.removeCredential(userId, id) }
    }
}
