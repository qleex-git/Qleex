package com.qleex.admin

import com.qleex.admin.dto.ChangeFeePromotionDto
import com.qleex.admin.dto.ChangePlatformFeeDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminUserCommandServiceTest {

    private val userRepository: UserRepository = mock()
    private val identityRepository: UserAuthIdentityRepository = mock()
    private val refreshTokenRepository: com.qleex.users.repository.RefreshTokenRepository = mock()
    private val masterRepository: MasterProfileRepository = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService = mock()
    private val notificationService: com.qleex.bot.NotificationService = mock()
    private val request: HttpServletRequest = mock()

    private val now = Instant.parse("2026-05-07T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val staffRoleGrantRequestRepository: StaffRoleGrantRequestRepository = mock()
    private val staffAuthProperties = com.qleex.auth.StaffAuthProperties()
    private val restrictionService: com.qleex.trust.RestrictionService = mock()

    private val service = AdminUserCommandService(
        userRepository, identityRepository, refreshTokenRepository, masterRepository, adminAuditService, lifecycleEmailService,
        notificationService, staffRoleGrantRequestRepository, staffAuthProperties, restrictionService,
            com.qleex.common.config.AppUrlProperties(adminBaseUrl = "https://admin.qleex.com"), clock,
    )

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val actor = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.ADMIN)

    private fun mockMaster(
        platformFeePercent: BigDecimal = BigDecimal("5.00"),
        feePromotionEndsAt: Instant? = null,
        feePromotionT7SentAt: Instant? = null,
    ): com.qleex.masters.entity.MasterProfile {
        val master = MasterTestFixtures.masterProfile(
            user = testUser(id = userId, role = Role.MASTER),
            id = masterId,
        ).apply {
            this.platformFeePercent = platformFeePercent
            this.feePromotionEndsAt = feePromotionEndsAt
            this.feePromotionT7SentAt = feePromotionT7SentAt
        }
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(master.user))
        whenever(masterRepository.findByUserId(eq(userId))).thenReturn(master)
        whenever(masterRepository.save(any<com.qleex.masters.entity.MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(identityRepository.findAllByUserId(eq(userId))).thenReturn(emptyList())
        return master
    }

    // ── changeFeePromotion ─────────────────────────────────────────────

    @Test
    fun `changeFeePromotion stores future deadline and clears t7 flag`() {
        val master = mockMaster(feePromotionT7SentAt = now.minus(Duration.ofDays(1)))
        val newDeadline = now.plus(Duration.ofDays(30))

        service.changeFeePromotion(
            userId,
            ChangeFeePromotionDto(feePromotionEndsAt = newDeadline, reason = "Extending for VIP"),
            actor, request,
        )

        assertEquals(newDeadline, master.feePromotionEndsAt)
        assertNull(master.feePromotionT7SentAt, "t7 flag must reset so next reminder fires for new window")
    }

    @Test
    fun `changeFeePromotion rejects deadline beyond 5 years`() {
        mockMaster()
        val tooFar = now.plus(Duration.ofDays(5L * 365L + 1L))

        val ex = assertThrows<BusinessRuleException> {
            service.changeFeePromotion(
                userId,
                ChangeFeePromotionDto(feePromotionEndsAt = tooFar, reason = "trying to grant 100 years"),
                actor, request,
            )
        }
        assertEquals("Промо-период не может быть длиннее 5 лет", ex.message)
    }

    @Test
    fun `changeFeePromotion at exactly 5 years is allowed`() {
        val master = mockMaster()
        val edge = now.plus(Duration.ofDays(5L * 365L))

        assertDoesNotThrow {
            service.changeFeePromotion(
                userId,
                ChangeFeePromotionDto(feePromotionEndsAt = edge, reason = "Founding tier — 5 years"),
                actor, request,
            )
        }
        assertEquals(edge, master.feePromotionEndsAt)
    }

    @Test
    fun `changeFeePromotion normalizes past timestamps to null`() {
        // Past dates collapse to null (= clear the promo). This keeps the partial
        // index small and the cron's window logic clean.
        val master = mockMaster(feePromotionEndsAt = now.plus(Duration.ofDays(10)))
        val pastDate = now.minus(Duration.ofDays(1))

        service.changeFeePromotion(
            userId,
            ChangeFeePromotionDto(feePromotionEndsAt = pastDate, reason = "Cancelling immediately"),
            actor, request,
        )

        assertNull(master.feePromotionEndsAt, "past timestamp must normalize to null")
    }

    @Test
    fun `changeFeePromotion accepts null deadline (Founding lifetime path)`() {
        val master = mockMaster(feePromotionEndsAt = now.plus(Duration.ofDays(10)))

        service.changeFeePromotion(
            userId,
            ChangeFeePromotionDto(feePromotionEndsAt = null, reason = "Granting Founding lifetime"),
            actor, request,
        )

        assertNull(master.feePromotionEndsAt)
    }

    @Test
    fun `changeFeePromotion rejects too-short reason after trimming`() {
        mockMaster()

        val ex = assertThrows<BusinessRuleException> {
            service.changeFeePromotion(
                userId,
                ChangeFeePromotionDto(feePromotionEndsAt = null, reason = "  hi   "),
                actor, request,
            )
        }
        assertEquals("Причина должна быть не менее 5 символов", ex.message)
    }

    @Test
    fun `changeStatus — ADMIN cannot ban a FINANCE staff member`() {
        val financeId = UUID.fromString("00000000-0000-0000-0000-0000000000fc")
        whenever(userRepository.findById(eq(financeId)))
            .thenReturn(Optional.of(testUser(id = financeId, role = Role.FINANCE)))

        val ex = assertThrows<BusinessRuleException> {
            service.changeStatus(
                financeId,
                com.qleex.admin.dto.ChangeStatusDto(
                    status = com.qleex.users.enums.UserStatus.BANNED, reason = "abuse case",
                ),
                actor, request, // actor is ADMIN
            )
        }
        assertEquals("Только SUPER_ADMIN может менять статус сотрудника этого уровня", ex.message)
    }

    @Test
    fun `changeStatus to SUSPENDED notifies the master (best-effort)`() {
        val master = mockMaster()
        master.user.telegramMasterChatId = 123L

        service.changeStatus(
            userId,
            com.qleex.admin.dto.ChangeStatusDto(status = com.qleex.users.enums.UserStatus.SUSPENDED, reason = "spam and abuse"),
            actor, request,
        )

        verify(notificationService).notifyMasterProfileSuspended(eq(123L), eq("spam and abuse"))
        verify(notificationService, never()).notifyMasterProfileReactivated(any())
    }

    @Test
    fun `changeStatus to BANNED notifies the master with the ban message`() {
        val master = mockMaster()
        master.user.telegramMasterChatId = 123L

        service.changeStatus(
            userId,
            com.qleex.admin.dto.ChangeStatusDto(status = com.qleex.users.enums.UserStatus.BANNED, reason = "fraudulent activity"),
            actor, request,
        )

        verify(notificationService).notifyMasterProfileBanned(eq(123L), eq("fraudulent activity"))
        verify(notificationService, never()).notifyMasterProfileSuspended(any(), any())
    }

    @Test
    fun `changeStatus back to ACTIVE from suspended notifies reactivation`() {
        val master = mockMaster()
        master.user.telegramMasterChatId = 123L
        master.user.status = com.qleex.users.enums.UserStatus.SUSPENDED

        service.changeStatus(
            userId,
            com.qleex.admin.dto.ChangeStatusDto(status = com.qleex.users.enums.UserStatus.ACTIVE, reason = "appeal accepted"),
            actor, request,
        )

        verify(notificationService).notifyMasterProfileReactivated(eq(123L))
    }

    @Test
    fun `changeFeePromotion audit metadata includes t7 cleared flag`() {
        mockMaster(feePromotionT7SentAt = now.minus(Duration.ofDays(1)))

        service.changeFeePromotion(
            userId,
            ChangeFeePromotionDto(feePromotionEndsAt = now.plus(Duration.ofDays(60)), reason = "extend promo"),
            actor, request,
        )

        val oldCaptor = argumentCaptor<String>()
        val newCaptor = argumentCaptor<String>()
        verify(adminAuditService).logDangerousAction(
            action = eq("CHANGE_FEE_PROMOTION"),
            actor = any<User>(),
            request = any(),
            entityType = eq("MASTER_PROFILE"),
            entityId = any(),
            reason = any(),
            oldValue = oldCaptor.capture(),
            newValue = newCaptor.capture(),
        )
        // Old value carries the prior endsAt (null) and that t7 was set; new value
        // captures the resulting state and the requested deadline so a forensic
        // reader can reconstruct intent vs effect.
        assert(oldCaptor.firstValue.contains("\"t7Sent\":true")) { "old: ${oldCaptor.firstValue}" }
        assert(newCaptor.firstValue.contains("\"t7Sent\":false")) { "new: ${newCaptor.firstValue}" }
        assert(newCaptor.firstValue.contains("\"requested\":")) { "new: ${newCaptor.firstValue}" }
    }

    // ── changePlatformFee + helper sanity ────────────────────────────────

    @Test
    fun `changePlatformFee still rejects too-short reason via shared helper`() {
        mockMaster()

        assertThrows<BusinessRuleException> {
            service.changePlatformFee(
                userId,
                ChangePlatformFeeDto(platformFeePercent = BigDecimal("3.00"), reason = " ok "),
                actor, request,
            )
        }
    }

    // ── Phase 2b — admin session management hierarchy guard ─────────────────

    private fun refreshTokenFor(target: User, rowId: UUID) = com.qleex.users.entity.RefreshToken(
        user = target, tokenHash = "h", expiresAt = now.plusSeconds(3600), createdAt = now, id = rowId,
    )

    @Test
    fun `revokeSession — ADMIN cannot revoke a SUPER_ADMIN's session`() {
        val target = testUser(id = userId, role = Role.SUPER_ADMIN)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(target))

        assertThrows<BusinessRuleException> { service.revokeSession(actor, userId, UUID.randomUUID(), "valid reason", request) }
        verify(refreshTokenRepository, org.mockito.kotlin.never()).delete(any())
    }

    @Test
    fun `revokeSession — cannot revoke own sessions via the admin endpoint`() {
        val self = testUser(id = requireNotNull(actor.id), role = Role.ADMIN)
        whenever(userRepository.findById(eq(requireNotNull(actor.id)))).thenReturn(Optional.of(self))

        assertThrows<BusinessRuleException> { service.revokeSession(actor, requireNotNull(actor.id), UUID.randomUUID(), "valid reason", request) }
    }

    @Test
    fun `revokeSession — ADMIN can revoke a SUPPORT's session (strictly-lower target)`() {
        val target = testUser(id = userId, role = Role.SUPPORT)
        val rowId = UUID.randomUUID()
        val rt = refreshTokenFor(target, rowId)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(target))
        whenever(refreshTokenRepository.findById(eq(rowId))).thenReturn(Optional.of(rt))

        service.revokeSession(actor, userId, rowId, "valid reason", request)
        verify(refreshTokenRepository).delete(rt)
    }

    @Test
    fun `listSessions — ADMIN listing a SUPER_ADMIN is rejected`() {
        val target = testUser(id = userId, role = Role.SUPER_ADMIN)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(target))

        assertThrows<BusinessRuleException> { service.listSessions(actor, userId) }
    }

    // ── Phase 3a — dual-control on high-privilege grants ────────────────────

    @Test
    fun `changeRole — dual-control ON queues a pending request and does NOT apply the role`() {
        val superActor = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000ff"), role = Role.SUPER_ADMIN)
        val dualControl = AdminUserCommandService(
            userRepository, identityRepository, refreshTokenRepository, masterRepository, adminAuditService, lifecycleEmailService,
            notificationService, staffRoleGrantRequestRepository, com.qleex.auth.StaffAuthProperties(dualControlRequired = true), restrictionService,
            com.qleex.common.config.AppUrlProperties(adminBaseUrl = "https://admin.qleex.com"), clock,
        )
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(testUser(id = userId, role = Role.SUPPORT)))
        whenever(staffRoleGrantRequestRepository.existsByTargetUserIdAndStatus(eq(userId), eq(StaffRoleGrantStatus.PENDING))).thenReturn(false)
        whenever(staffRoleGrantRequestRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(identityRepository.findAllByUserId(eq(userId))).thenReturn(emptyList())

        val result = dualControl.changeRole(
            userId, com.qleex.admin.dto.ChangeRoleDto(role = Role.ADMIN, reason = "promote to admin"), superActor, request,
        )

        assertTrue(result.pendingApproval)
        verify(staffRoleGrantRequestRepository).save(any())
        verify(userRepository, never()).updateRole(any(), any())
    }

    @Test
    fun `changeRole — dual-control ON also queues a FINANCE grant (high-privilege)`() {
        val superActor = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000ff"), role = Role.SUPER_ADMIN)
        val dualControl = AdminUserCommandService(
            userRepository, identityRepository, refreshTokenRepository, masterRepository, adminAuditService, lifecycleEmailService,
            notificationService, staffRoleGrantRequestRepository, com.qleex.auth.StaffAuthProperties(dualControlRequired = true), restrictionService,
            com.qleex.common.config.AppUrlProperties(adminBaseUrl = "https://admin.qleex.com"), clock,
        )
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(testUser(id = userId, role = Role.SUPPORT)))
        whenever(staffRoleGrantRequestRepository.existsByTargetUserIdAndStatus(eq(userId), eq(StaffRoleGrantStatus.PENDING))).thenReturn(false)
        whenever(staffRoleGrantRequestRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(identityRepository.findAllByUserId(eq(userId))).thenReturn(emptyList())

        val result = dualControl.changeRole(
            userId, com.qleex.admin.dto.ChangeRoleDto(role = Role.FINANCE, reason = "promote to finance"), superActor, request,
        )

        assertTrue(result.pendingApproval)
        verify(userRepository, never()).updateRole(any(), any())
    }

    @Test
    fun `changeRole — dual-control OFF (default) applies the role directly`() {
        val superActor = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000ff"), role = Role.SUPER_ADMIN)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(testUser(id = userId, role = Role.SUPPORT)))
        whenever(identityRepository.findAllByUserId(eq(userId))).thenReturn(emptyList())

        val result = service.changeRole(
            userId, com.qleex.admin.dto.ChangeRoleDto(role = Role.ADMIN, reason = "promote to admin"), superActor, request,
        )

        org.junit.jupiter.api.Assertions.assertFalse(result.pendingApproval)
        verify(userRepository).updateRole(eq(userId), eq(Role.ADMIN))
        verify(staffRoleGrantRequestRepository, never()).save(any())
    }

    // ── ban/suspend cancels future bookings (Phase 2) ──────────────────────────

    private fun serviceWithBookings(
        bookingLifecycle: com.qleex.bookings.BookingLifecycleCommandService,
        bookingRepo: com.qleex.bookings.repository.BookingRepository,
    ) = AdminUserCommandService(
        userRepository, identityRepository, refreshTokenRepository, masterRepository, adminAuditService, lifecycleEmailService,
        notificationService, staffRoleGrantRequestRepository, staffAuthProperties, restrictionService,
        com.qleex.common.config.AppUrlProperties(adminBaseUrl = "https://admin.qleex.com"), clock,
        bookingLifecycle, bookingRepo,
    )

    @Test
    fun `banning a master cancels their future bookings`() {
        val bookingLifecycle: com.qleex.bookings.BookingLifecycleCommandService = mock()
        val bookingRepo: com.qleex.bookings.repository.BookingRepository = mock()
        val svc = serviceWithBookings(bookingLifecycle, bookingRepo)
        mockMaster() // wires userRepository.findById + masterRepository.findByUserId(masterId owner)
        val b1 = UUID.randomUUID()
        val b2 = UUID.randomUUID()
        whenever(bookingRepo.findFutureNonTerminalBookingIdsByMaster(eq(masterId), any(), any()))
            .thenReturn(listOf(b1, b2))
        whenever(bookingRepo.findFutureNonTerminalBookingIdsByClient(eq(userId), any(), any()))
            .thenReturn(emptyList())

        svc.changeStatus(
            userId,
            com.qleex.admin.dto.ChangeStatusDto(status = com.qleex.users.enums.UserStatus.BANNED, reason = "fraudulent activity"),
            actor, request,
        )

        verify(bookingLifecycle).adminCancelBookingInNewTx(eq(b1), any(), eq(actor))
        verify(bookingLifecycle).adminCancelBookingInNewTx(eq(b2), any(), eq(actor))
    }

    @Test
    fun `suspending a client cancels their future bookings (no master-side lookup)`() {
        val bookingLifecycle: com.qleex.bookings.BookingLifecycleCommandService = mock()
        val bookingRepo: com.qleex.bookings.repository.BookingRepository = mock()
        val svc = serviceWithBookings(bookingLifecycle, bookingRepo)
        val clientUser = testUser(id = userId, role = Role.CLIENT)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(clientUser))
        whenever(masterRepository.findByUserId(eq(userId))).thenReturn(null) // not a master
        whenever(identityRepository.findAllByUserId(eq(userId))).thenReturn(emptyList())
        val b1 = UUID.randomUUID()
        whenever(bookingRepo.findFutureNonTerminalBookingIdsByClient(eq(userId), any(), any()))
            .thenReturn(listOf(b1))

        svc.changeStatus(
            userId,
            com.qleex.admin.dto.ChangeStatusDto(status = com.qleex.users.enums.UserStatus.SUSPENDED, reason = "spam and abuse"),
            actor, request,
        )

        verify(bookingRepo, never()).findFutureNonTerminalBookingIdsByMaster(any(), any(), any())
        verify(bookingLifecycle).adminCancelBookingInNewTx(eq(b1), any(), eq(actor))
    }

    @Test
    fun `reactivating a user does not cancel any bookings`() {
        val bookingLifecycle: com.qleex.bookings.BookingLifecycleCommandService = mock()
        val bookingRepo: com.qleex.bookings.repository.BookingRepository = mock()
        val svc = serviceWithBookings(bookingLifecycle, bookingRepo)
        val suspended = testUser(id = userId, role = Role.MASTER, status = com.qleex.users.enums.UserStatus.SUSPENDED)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(suspended))
        whenever(masterRepository.findByUserId(eq(userId))).thenReturn(null)
        whenever(identityRepository.findAllByUserId(eq(userId))).thenReturn(emptyList())

        svc.changeStatus(
            userId,
            com.qleex.admin.dto.ChangeStatusDto(status = com.qleex.users.enums.UserStatus.ACTIVE, reason = "appeal upheld"),
            actor, request,
        )

        verify(bookingLifecycle, never()).adminCancelBookingInNewTx(any(), any(), any())
    }
}
