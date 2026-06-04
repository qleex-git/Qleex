package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.auth.staffinvite.StaffInviteTokenService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * Permission split + hierarchy guards for staff provisioning:
 *  - SUPER_ADMIN may create/remove ADMIN + SUPPORT; ADMIN only SUPPORT.
 *  - no self-removal; SUPER_ADMIN cannot be removed via this surface.
 *  - confirm-email consumes the invite token and flips EMAIL identity → verified.
 */
@ExtendWith(MockitoExtension::class)
class StaffManagementServiceTest {

    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var identityRepository: UserAuthIdentityRepository
    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository
    @Mock lateinit var staffInviteTokenService: StaffInviteTokenService
    @Mock lateinit var passwordEncoder: PasswordEncoder
    @Mock lateinit var lifecycleEmailService: LifecycleEmailService
    @Mock lateinit var adminAuditService: AdminAuditService

    private lateinit var service: StaffManagementService
    private val request: HttpServletRequest = mock()
    private val appUrlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )

    private val superAdminId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val adminId = UUID.fromString("00000000-0000-0000-0000-0000000000bb")

    @BeforeEach
    fun setUp() {
        service = StaffManagementService(
            userRepository, identityRepository, refreshTokenRepository, staffInviteTokenService,
            passwordEncoder, lifecycleEmailService, appUrlProperties, adminAuditService,
        )
    }

    @Test
    fun `createStaff — ADMIN cannot create another ADMIN`() {
        val actor = testUser(id = adminId, role = Role.ADMIN)

        assertThrows(BusinessRuleException::class.java) {
            service.createStaff(actor, "new-admin@qleex.com", "New Admin", Role.ADMIN, request)
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `createStaff — CLIENT role rejected (invite only mints ADMIN or SUPPORT)`() {
        val actor = testUser(id = superAdminId, role = Role.SUPER_ADMIN)

        assertThrows(BusinessRuleException::class.java) {
            service.createStaff(actor, "x@qleex.com", "X", Role.CLIENT, request)
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `createStaff — ADMIN can create SUPPORT (unverified identity + temp password + invite)`() {
        val actor = testUser(id = adminId, role = Role.ADMIN)
        whenever(identityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()))
            .thenReturn(null)
        val saved = testUser(role = Role.SUPPORT)
        whenever(userRepository.save(any())).thenReturn(saved)
        whenever(passwordEncoder.encode(any())).thenReturn("hash")
        whenever(staffInviteTokenService.issue(any(), any()))
            .thenReturn(StaffInviteTokenService.IssuedInvite("raw-token", Instant.parse("2026-06-05T00:00:00Z")))

        val result = service.createStaff(actor, "support@qleex.com", "Sup Port", Role.SUPPORT, request)

        assertEquals(Role.SUPPORT, result.role)
        assertEquals(true, result.invitePending)
        verify(userRepository).save(any())
        verify(staffInviteTokenService).issue(eq("support@qleex.com"), eq(Role.SUPPORT))
    }

    @Test
    fun `createStaff — SUPER_ADMIN can create ADMIN`() {
        val actor = testUser(id = superAdminId, role = Role.SUPER_ADMIN)
        whenever(identityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()))
            .thenReturn(null)
        whenever(userRepository.save(any())).thenReturn(testUser(role = Role.ADMIN))
        whenever(passwordEncoder.encode(any())).thenReturn("hash")
        whenever(staffInviteTokenService.issue(any(), any()))
            .thenReturn(StaffInviteTokenService.IssuedInvite("raw", Instant.parse("2026-06-05T00:00:00Z")))

        val result = service.createStaff(actor, "admin2@qleex.com", "Admin Two", Role.ADMIN, request)

        assertEquals(Role.ADMIN, result.role)
        verify(staffInviteTokenService).issue(eq("admin2@qleex.com"), eq(Role.ADMIN))
    }

    @Test
    fun `removeStaff — self-removal blocked`() {
        val actor = testUser(id = adminId, role = Role.ADMIN)
        whenever(userRepository.findById(adminId)).thenReturn(Optional.of(actor))

        assertThrows(BusinessRuleException::class.java) {
            service.removeStaff(actor, adminId, request)
        }
        verify(userRepository, never()).updateRole(any(), any())
    }

    @Test
    fun `removeStaff — ADMIN cannot remove another ADMIN`() {
        val actor = testUser(id = adminId, role = Role.ADMIN)
        val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.ADMIN)))

        assertThrows(BusinessRuleException::class.java) {
            service.removeStaff(actor, targetId, request)
        }
        verify(userRepository, never()).updateRole(any(), any())
    }

    @Test
    fun `removeStaff — SUPER_ADMIN cannot be removed via this surface`() {
        val actor = testUser(id = adminId, role = Role.SUPER_ADMIN).apply { }
        val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000dd")
        // actor is SUPER_ADMIN so assertCanManage(SUPER_ADMIN target) — but targetRole SUPER_ADMIN
        // is not ADMIN/SUPPORT → assertCanManage already rejects; the explicit last-line guard is
        // belt-and-suspenders. Either way: no demotion happens.
        whenever(userRepository.findById(targetId))
            .thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPER_ADMIN)))

        assertThrows(BusinessRuleException::class.java) {
            service.removeStaff(actor, targetId, request)
        }
        verify(userRepository, never()).updateRole(any(), any())
    }

    @Test
    fun `removeStaff — SUPER_ADMIN removes SUPPORT (demote to CLIENT + revoke sessions)`() {
        val actor = testUser(id = superAdminId, role = Role.SUPER_ADMIN)
        val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000ee")
        whenever(userRepository.findById(targetId)).thenReturn(Optional.of(testUser(id = targetId, role = Role.SUPPORT)))
        whenever(identityRepository.findAllByUserId(targetId)).thenReturn(emptyList())

        service.removeStaff(actor, targetId, request)

        verify(userRepository).updateRole(eq(targetId), eq(Role.CLIENT))
        verify(refreshTokenRepository).deleteAllByUserId(targetId)
    }

    @Test
    fun `confirmEmail — consumes token and marks EMAIL identity verified`() {
        whenever(staffInviteTokenService.consume("raw"))
            .thenReturn(StaffInviteTokenService.ConsumedInvite("support@qleex.com", Role.SUPPORT))
        val identity = com.qleex.users.entity.UserAuthIdentity(
            user = testUser(role = Role.SUPPORT), provider = AuthProvider.EMAIL,
            providerUserId = "support@qleex.com", verified = false,
        )
        whenever(identityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()))
            .thenReturn(identity)

        service.confirmEmail("raw")

        assertEquals(true, identity.verified)
        verify(identityRepository).save(identity)
    }

    @Test
    fun `changeStaffEmail — repoints identity to new unverified address, resets pw, revokes, reinvites`() {
        val actor = testUser(id = superAdminId, role = Role.SUPER_ADMIN)
        val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000f1")
        val target = testUser(id = targetId, role = Role.SUPPORT)
        whenever(userRepository.findByIdForUpdate(targetId)).thenReturn(target)
        val identity = com.qleex.users.entity.UserAuthIdentity(
            user = target, provider = AuthProvider.EMAIL, providerUserId = "old@qleex.com", verified = true,
        )
        whenever(identityRepository.findAllByUserId(targetId)).thenReturn(listOf(identity))
        whenever(identityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()))
            .thenReturn(null)
        whenever(passwordEncoder.encode(any())).thenReturn("hash")
        whenever(staffInviteTokenService.issue(any(), any()))
            .thenReturn(StaffInviteTokenService.IssuedInvite("raw", Instant.parse("2026-06-05T00:00:00Z")))

        service.changeStaffEmail(actor, targetId, "New@Qleex.com", request)

        assertEquals("new@qleex.com", identity.providerUserId)
        assertEquals(false, identity.verified)
        assertEquals(true, target.mustChangePassword)
        verify(refreshTokenRepository).deleteAllByUserId(targetId)
        verify(staffInviteTokenService).issue(eq("new@qleex.com"), eq(Role.SUPPORT))
    }

    @Test
    fun `changeStaffEmail — rejects an address already used by another user`() {
        val actor = testUser(id = superAdminId, role = Role.SUPER_ADMIN)
        val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000f2")
        val otherId = UUID.fromString("00000000-0000-0000-0000-0000000000f3")
        val target = testUser(id = targetId, role = Role.SUPPORT)
        whenever(userRepository.findByIdForUpdate(targetId)).thenReturn(target)
        val identity = com.qleex.users.entity.UserAuthIdentity(
            user = target, provider = AuthProvider.EMAIL, providerUserId = "old@qleex.com", verified = true,
        )
        whenever(identityRepository.findAllByUserId(targetId)).thenReturn(listOf(identity))
        whenever(identityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any()))
            .thenReturn(
                com.qleex.users.entity.UserAuthIdentity(
                    user = testUser(id = otherId, role = Role.CLIENT), provider = AuthProvider.EMAIL,
                    providerUserId = "taken@qleex.com", verified = true,
                ),
            )

        assertThrows(BusinessRuleException::class.java) {
            service.changeStaffEmail(actor, targetId, "taken@qleex.com", request)
        }
        verify(refreshTokenRepository, never()).deleteAllByUserId(any())
        verify(staffInviteTokenService, never()).issue(any(), any())
    }

    @Test
    fun `changeStaffEmail — cannot change own email`() {
        val actor = testUser(id = superAdminId, role = Role.SUPER_ADMIN)
        whenever(userRepository.findByIdForUpdate(superAdminId)).thenReturn(actor)

        assertThrows(BusinessRuleException::class.java) {
            service.changeStaffEmail(actor, superAdminId, "self@qleex.com", request)
        }
        verify(staffInviteTokenService, never()).issue(any(), any())
    }

    @Test
    fun `changeStaffEmail — ADMIN cannot change another ADMIN's email`() {
        val actor = testUser(id = adminId, role = Role.ADMIN)
        val targetId = UUID.fromString("00000000-0000-0000-0000-0000000000f4")
        whenever(userRepository.findByIdForUpdate(targetId)).thenReturn(testUser(id = targetId, role = Role.ADMIN))

        assertThrows(BusinessRuleException::class.java) {
            service.changeStaffEmail(actor, targetId, "x@qleex.com", request)
        }
        verify(staffInviteTokenService, never()).issue(any(), any())
    }
}
