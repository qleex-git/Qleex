package com.qleex.admin

import com.qleex.admin.dto.AdminUserDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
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
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StaffRoleGrantServiceTest {

    private val requestRepository: StaffRoleGrantRequestRepository = mock()
    private val userRepository: UserRepository = mock()
    private val identityRepository: UserAuthIdentityRepository = mock()
    private val adminUserCommandService: AdminUserCommandService = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val auditService: com.qleex.audit.AuditService = mock()
    private val request: HttpServletRequest = mock()

    private val now = Instant.parse("2026-06-04T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val service = StaffRoleGrantService(
        requestRepository, userRepository, identityRepository, adminUserCommandService, adminAuditService, auditService, clock,
    )

    private val requestId = UUID.fromString("00000000-0000-0000-0000-0000000000a0")
    private val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val requesterId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val approverId = UUID.fromString("00000000-0000-0000-0000-0000000000a3")
    private val approver = testUser(id = approverId, role = Role.SUPER_ADMIN)

    private fun pendingRequest(expiresAt: Instant = now.plusSeconds(3600)) = StaffRoleGrantRequest(
        targetUserId = targetId,
        requestedRole = Role.ADMIN,
        requestedByUserId = requesterId,
        reason = "promote to admin",
        expiresAt = expiresAt,
        createdAt = now,
        id = requestId,
    )

    @Test
    fun `approve — happy path applies the role and marks APPROVED`() {
        val req = pendingRequest()
        val target = testUser(id = targetId, role = Role.SUPPORT)
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(target))
        whenever(userRepository.findById(requesterId)).thenReturn(Optional.of(testUser(id = requesterId, role = Role.SUPER_ADMIN)))
        whenever(adminUserCommandService.applyRoleChange(any(), eq(Role.ADMIN), any(), any(), any()))
            .thenReturn(AdminUserDto.from(testUser(id = targetId, role = Role.ADMIN), emptyList()))

        service.approve(requestId, "looks good", approver, request)

        verify(adminUserCommandService).applyRoleChange(eq(target), eq(Role.ADMIN), eq(approver), any(), any())
        assertEquals(StaffRoleGrantStatus.APPROVED, req.status)
        assertEquals(approverId, req.approvedByUserId)
    }

    @Test
    fun `approve — self-approval (approver == requester) is forbidden`() {
        val req = pendingRequest()
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        val selfApprover = testUser(id = requesterId, role = Role.SUPER_ADMIN)

        assertThrows<BusinessRuleException> { service.approve(requestId, null, selfApprover, request) }
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — approver cannot approve their own promotion (approver == target)`() {
        val req = pendingRequest()
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        val targetApprover = testUser(id = targetId, role = Role.SUPER_ADMIN)

        assertThrows<BusinessRuleException> { service.approve(requestId, null, targetApprover, request) }
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — non-SUPER_ADMIN approver rejected`() {
        val req = pendingRequest()
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        val adminApprover = testUser(id = approverId, role = Role.ADMIN)

        assertThrows<BusinessRuleException> { service.approve(requestId, null, adminApprover, request) }
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — expired request rejected and marked EXPIRED`() {
        val req = pendingRequest(expiresAt = now.minusSeconds(1))
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)

        assertThrows<BusinessRuleException> { service.approve(requestId, null, approver, request) }
        assertEquals(StaffRoleGrantStatus.EXPIRED, req.status)
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — inactive target rejected`() {
        val req = pendingRequest()
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        whenever(userRepository.findById(targetId))
            .thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPPORT).apply { status = UserStatus.BANNED }))

        assertThrows<BusinessRuleException> { service.approve(requestId, null, approver, request) }
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — already-resolved request rejected`() {
        val req = pendingRequest().apply { status = StaffRoleGrantStatus.APPROVED }
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)

        assertThrows<BusinessRuleException> { service.approve(requestId, null, approver, request) }
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — stale request (target already at-or-above requested role) is rejected, not a downgrade`() {
        val req = pendingRequest() // requestedRole = ADMIN
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        // Target was promoted to SUPER_ADMIN during the TTL — approving the stale ADMIN request must NOT downgrade.
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPER_ADMIN)))

        assertThrows<BusinessRuleException> { service.approve(requestId, null, approver, request) }
        assertEquals(StaffRoleGrantStatus.EXPIRED, req.status)
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `approve — requester no longer SUPER_ADMIN is rejected`() {
        val req = pendingRequest()
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPPORT)))
        whenever(userRepository.findById(requesterId)).thenReturn(Optional.of(testUser(id = requesterId, role = Role.ADMIN))) // demoted

        assertThrows<BusinessRuleException> { service.approve(requestId, null, approver, request) }
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }

    @Test
    fun `reject — marks REJECTED without applying the role`() {
        val req = pendingRequest()
        whenever(requestRepository.findByIdForUpdate(requestId)).thenReturn(req)

        service.reject(requestId, "not now", approver, request)

        assertEquals(StaffRoleGrantStatus.REJECTED, req.status)
        verify(adminUserCommandService, never()).applyRoleChange(any(), any(), any(), any(), any())
    }
}
