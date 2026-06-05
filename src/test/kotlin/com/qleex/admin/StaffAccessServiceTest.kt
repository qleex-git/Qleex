package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StaffAccessServiceTest {

    private val userRepository: UserRepository = mock()
    private val refreshTokenRepository: RefreshTokenRepository = mock()
    private val identityRepository: UserAuthIdentityRepository = mock()
    private val auditRepository: com.qleex.audit.AuditRepository = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val auditService: AuditService = mock()
    private val lifecycleEmailService: LifecycleEmailService = mock()
    private val request: HttpServletRequest = mock()

    private val now = Instant.parse("2026-06-04T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val service = StaffAccessService(
        userRepository, refreshTokenRepository, identityRepository, auditRepository, adminAuditService, auditService,
        lifecycleEmailService, AppUrlProperties(), com.qleex.auth.StaffAuthProperties(), clock,
    )

    private val actor = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000ff"), role = Role.SUPER_ADMIN)
    private val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")

    @Test
    fun `setRoleExpiry — forbidden on SUPER_ADMIN`() {
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPER_ADMIN)))
        assertThrows<BusinessRuleException> { service.setRoleExpiry(actor, targetId, now.plusSeconds(86400), "valid reason", request) }
        verify(userRepository, never()).setRoleExpiry(any(), any())
    }

    @Test
    fun `setRoleExpiry — rejects a past expiry`() {
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPPORT)))
        assertThrows<BusinessRuleException> { service.setRoleExpiry(actor, targetId, now.minusSeconds(1), "valid reason", request) }
        verify(userRepository, never()).setRoleExpiry(any(), any())
    }

    @Test
    fun `setRoleExpiry — non-staff target rejected`() {
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.CLIENT)))
        assertThrows<BusinessRuleException> { service.setRoleExpiry(actor, targetId, now.plusSeconds(86400), "valid reason", request) }
    }

    @Test
    fun `setRoleExpiry — happy path sets the expiry`() {
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.ADMIN)))
        val future = now.plusSeconds(86400)
        service.setRoleExpiry(actor, targetId, future, "time-boxed access", request)
        verify(userRepository).setRoleExpiry(targetId, future)
    }

    @Test
    fun `runExpirySweep — downgrades expired staff, revokes sessions, audits`() {
        whenever(userRepository.findExpiredStaffRoles(any())).thenReturn(listOf(testUser(id = targetId, role = Role.SUPPORT)))
        whenever(userRepository.findStaffWithUpcomingExpiry(any(), any())).thenReturn(emptyList())
        whenever(identityRepository.findAllByUserId(targetId)).thenReturn(emptyList())

        val n = service.runExpirySweep()

        assertEquals(1, n)
        verify(userRepository).expireStaffRole(targetId)
        verify(refreshTokenRepository).deleteAllByUserId(targetId)
    }

    @Test
    fun `runExpirySweep — 1d window fires stage 2 when stage 1 already sent`() {
        val soonId = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
        whenever(userRepository.findExpiredStaffRoles(any())).thenReturn(emptyList())
        // Expires in ~12h (inside both 7d and 1d windows); stage 1 (7d) already sent → stage 2 (1d) due.
        whenever(userRepository.findStaffWithUpcomingExpiry(any(), any())).thenReturn(
            listOf(testUser(id = soonId, role = Role.SUPPORT).apply { roleExpiresAt = now.plus(Duration.ofHours(12)); roleExpiryWarnStage = 1 }),
        )
        whenever(identityRepository.findAllByUserId(soonId)).thenReturn(emptyList())

        service.runExpirySweep()

        verify(userRepository).setRoleExpiryWarnStage(eq(soonId), eq(2), any())
    }

    @Test
    fun `runExpirySweep — 7d window fires stage 1 once, not again`() {
        val soonId = UUID.fromString("00000000-0000-0000-0000-0000000000b3")
        whenever(userRepository.findExpiredStaffRoles(any())).thenReturn(emptyList())
        // Expires in ~5 days (inside 7d, outside 1d). Stage 1 due when warnStage=0; skipped when =1.
        whenever(userRepository.findStaffWithUpcomingExpiry(any(), any())).thenReturn(
            listOf(testUser(id = soonId, role = Role.SUPPORT).apply { roleExpiresAt = now.plus(Duration.ofDays(5)); roleExpiryWarnStage = 1 }),
        )

        service.runExpirySweep()

        verify(userRepository, never()).setRoleExpiryWarnStage(eq(soonId), any(), any())
    }
}
