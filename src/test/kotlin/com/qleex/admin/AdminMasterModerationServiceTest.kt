package com.qleex.admin

import com.qleex.admin.dto.ModerateMasterDto
import com.qleex.audit.AdminAuditService
import com.qleex.bookings.BookingLifecycleCommandService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.enums.ModerationRejectionCategory
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** Unit coverage for the V23 admin master-PROFILE moderation state machine. */
class AdminMasterModerationServiceTest {

    private val masterRepository: MasterProfileRepository = mock()
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository = mock()
    private val bookingRepository: BookingRepository = mock()
    private val bookingLifecycleCommandService: BookingLifecycleCommandService = mock()
    private val notificationService: NotificationService = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val clock = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC)
    private val service = AdminMasterModerationService(
        masterRepository, portfolioPhotoRepository, bookingRepository,
        bookingLifecycleCommandService, notificationService, adminAuditService, clock,
    )

    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val actor = testUser(role = Role.ADMIN)
    private val request: HttpServletRequest = mock()

    private fun master(
        status: MasterModerationStatus,
        chatId: Long? = 12345L,
    ) = MasterTestFixtures.masterProfile(
        user = testUser(role = Role.MASTER, telegramMasterChatId = chatId),
        id = masterId,
    ).apply {
        moderationStatus = status
        submittedAt = Instant.parse("2026-06-14T09:00:00Z")
    }

    // ── approve ──────────────────────────────────────────────────────────────

    @Test
    fun `approve transitions PENDING to APPROVED clearing reason and notifying`() {
        val m = master(MasterModerationStatus.PENDING).apply {
            moderationReasonCategory = ModerationRejectionCategory.OTHER
            moderationReasonNote = "old note"
        }
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = service.approve(masterId, actor, request)

        assertEquals(MasterModerationStatus.APPROVED, m.moderationStatus)
        assertNull(m.moderationReasonCategory)
        assertNull(m.moderationReasonNote)
        assertEquals(actor.id, m.moderatedBy)
        assertEquals("APPROVED", dto.moderationStatus)
        verify(notificationService).notifyMasterProfileApproved(12345L)
        verify(adminAuditService).logDangerousAction(
            action = eq("APPROVE_MASTER_PROFILE"), actor = any(), request = any(),
            entityType = eq("MASTER_PROFILE"), entityId = eq(masterId.toString()),
            reason = any(), oldValue = eq("PENDING"), newValue = eq("APPROVED"),
        )
    }

    @Test
    fun `approve on an already-APPROVED profile is a 409 illegal transition`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))

        assertThrows(BusinessRuleException::class.java) { service.approve(masterId, actor, request) }
        verify(masterRepository, never()).save(any())
    }

    // ── reject ───────────────────────────────────────────────────────────────

    @Test
    fun `reject transitions PENDING to REJECTED with category and note`() {
        val m = master(MasterModerationStatus.PENDING)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = service.reject(
            masterId,
            ModerateMasterDto(ModerationRejectionCategory.PHOTO_QUALITY, "  размытое фото  "),
            actor, request,
        )

        assertEquals(MasterModerationStatus.REJECTED, m.moderationStatus)
        assertEquals(ModerationRejectionCategory.PHOTO_QUALITY, m.moderationReasonCategory)
        assertEquals("размытое фото", m.moderationReasonNote)
        assertEquals("REJECTED", dto.moderationStatus)
        verify(notificationService).notifyMasterProfileRejected(12345L, "размытое фото")
    }

    @Test
    fun `reject with a blank note is rejected`() {
        val m = master(MasterModerationStatus.PENDING)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))

        assertThrows(BusinessRuleException::class.java) {
            service.reject(masterId, ModerateMasterDto(ModerationRejectionCategory.OTHER, "   "), actor, request)
        }
        verify(masterRepository, never()).save(any())
    }

    @Test
    fun `reject on a non-PENDING profile is a 409 illegal transition`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))

        assertThrows(BusinessRuleException::class.java) {
            service.reject(masterId, ModerateMasterDto(ModerationRejectionCategory.OTHER, "nope"), actor, request)
        }
    }

    // ── block ────────────────────────────────────────────────────────────────

    @Test
    fun `block transitions APPROVED to BLOCKED and cancels future bookings`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }
        val b1 = UUID.randomUUID()
        val b2 = UUID.randomUUID()
        whenever(
            bookingRepository.findFutureNonTerminalBookingIdsByMaster(
                eq(masterId), any(),
                eq(listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)),
            ),
        ).thenReturn(listOf(b1, b2))

        val dto = service.block(
            masterId,
            ModerateMasterDto(ModerationRejectionCategory.SUSPECTED_FRAUD, "fraud ring"),
            actor, request,
        )

        assertEquals(MasterModerationStatus.BLOCKED, m.moderationStatus)
        assertEquals("BLOCKED", dto.moderationStatus)
        // FIX 1: each cancel runs in its OWN transaction so a failure can't poison
        // the block's transaction → block() calls adminCancelBookingInNewTx.
        verify(bookingLifecycleCommandService).adminCancelBookingInNewTx(eq(b1), any(), eq(actor))
        verify(bookingLifecycleCommandService).adminCancelBookingInNewTx(eq(b2), any(), eq(actor))
        verify(notificationService).notifyMasterProfileBlocked(12345L, "fraud ring")
    }

    @Test
    fun `block transitions PENDING to BLOCKED (any source state to BLOCKED)`() {
        val m = master(MasterModerationStatus.PENDING)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(
            bookingRepository.findFutureNonTerminalBookingIdsByMaster(eq(masterId), any(), any()),
        ).thenReturn(emptyList())

        val dto = service.block(
            masterId,
            ModerateMasterDto(ModerationRejectionCategory.SUSPECTED_FRAUD, "fraud"),
            actor, request,
        )

        assertEquals(MasterModerationStatus.BLOCKED, m.moderationStatus)
        assertEquals("BLOCKED", dto.moderationStatus)
    }

    @Test
    fun `block transitions REJECTED to BLOCKED (any source state to BLOCKED)`() {
        val m = master(MasterModerationStatus.REJECTED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(
            bookingRepository.findFutureNonTerminalBookingIdsByMaster(eq(masterId), any(), any()),
        ).thenReturn(emptyList())

        val dto = service.block(
            masterId,
            ModerateMasterDto(ModerationRejectionCategory.SUSPECTED_FRAUD, "fraud"),
            actor, request,
        )

        assertEquals(MasterModerationStatus.BLOCKED, m.moderationStatus)
        assertEquals("BLOCKED", dto.moderationStatus)
        verify(adminAuditService).logDangerousAction(
            action = eq("BLOCK_MASTER_PROFILE"), actor = any(), request = any(),
            entityType = eq("MASTER_PROFILE"), entityId = eq(masterId.toString()),
            reason = any(), oldValue = eq("REJECTED"), newValue = eq("BLOCKED"),
        )
    }

    @Test
    fun `block still sets BLOCKED and cancels remaining bookings when one cancel throws (FIX 1)`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }
        val b1 = UUID.randomUUID()
        val b2 = UUID.randomUUID()
        val b3 = UUID.randomUUID()
        whenever(
            bookingRepository.findFutureNonTerminalBookingIdsByMaster(
                eq(masterId), any(),
                eq(listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)),
            ),
        ).thenReturn(listOf(b1, b2, b3))
        // b2 fails to cancel — must NOT roll back the BLOCKED save nor stop b1/b3.
        whenever(bookingLifecycleCommandService.adminCancelBookingInNewTx(eq(b2), any(), eq(actor)))
            .thenThrow(RuntimeException("cancel failed for b2"))

        val dto = service.block(
            masterId,
            ModerateMasterDto(ModerationRejectionCategory.SUSPECTED_FRAUD, "fraud ring"),
            actor, request,
        )

        // Master is still blocked despite the mid-loop cancel failure.
        assertEquals(MasterModerationStatus.BLOCKED, m.moderationStatus)
        assertEquals("BLOCKED", dto.moderationStatus)
        verify(masterRepository).save(m)
        // All three cancels were attempted (the failing one didn't abort the loop).
        verify(bookingLifecycleCommandService).adminCancelBookingInNewTx(eq(b1), any(), eq(actor))
        verify(bookingLifecycleCommandService).adminCancelBookingInNewTx(eq(b2), any(), eq(actor))
        verify(bookingLifecycleCommandService).adminCancelBookingInNewTx(eq(b3), any(), eq(actor))
        verify(notificationService).notifyMasterProfileBlocked(12345L, "fraud ring")
    }

    @Test
    fun `block on an already-BLOCKED profile is a 409`() {
        val m = master(MasterModerationStatus.BLOCKED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))

        assertThrows(BusinessRuleException::class.java) {
            service.block(masterId, ModerateMasterDto(ModerationRejectionCategory.OTHER, "again"), actor, request)
        }
        verify(masterRepository, never()).save(any())
    }

    // ── unblock ──────────────────────────────────────────────────────────────

    @Test
    fun `unblock transitions BLOCKED to APPROVED clearing reason and notifying`() {
        val m = master(MasterModerationStatus.BLOCKED).apply {
            moderationReasonCategory = ModerationRejectionCategory.SUSPECTED_FRAUD
            moderationReasonNote = "was blocked"
        }
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = service.unblock(masterId, "appeal approved", actor, request)

        assertEquals(MasterModerationStatus.APPROVED, m.moderationStatus)
        assertNull(m.moderationReasonCategory)
        assertNull(m.moderationReasonNote)
        assertEquals(actor.id, m.moderatedBy)
        assertEquals("APPROVED", dto.moderationStatus)
        verify(notificationService).notifyMasterProfileUnblocked(12345L)
        verify(adminAuditService).logDangerousAction(
            action = eq("UNBLOCK_MASTER_PROFILE"), actor = any(), request = any(),
            entityType = eq("MASTER_PROFILE"), entityId = eq(masterId.toString()),
            reason = any(), oldValue = eq("BLOCKED"), newValue = eq("APPROVED"),
        )
    }

    @Test
    fun `unblock on a non-BLOCKED profile is a 409 illegal transition`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))

        assertThrows(BusinessRuleException::class.java) { service.unblock(masterId, "restore please", actor, request) }
        verify(masterRepository, never()).save(any())
    }

    @Test
    fun `unblock with a too-short reason is rejected before loading the profile`() {
        assertThrows(BusinessRuleException::class.java) { service.unblock(masterId, "no", actor, request) }
        verify(masterRepository, never()).findByIdForUpdate(any())
    }

    @Test
    fun `a notification failure does not abort the moderation transition`() {
        val m = master(MasterModerationStatus.PENDING)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(notificationService.notifyMasterProfileApproved(any()))
            .thenThrow(RuntimeException("telegram down"))

        // Must not throw — the approve commits regardless of the notification.
        service.approve(masterId, actor, request)
        assertEquals(MasterModerationStatus.APPROVED, m.moderationStatus)
    }

    // ── pause / unpause (Phase 4) ──────────────────────────────────────────────

    @Test
    fun `pause transitions APPROVED to PAUSED with reason and does NOT cancel bookings`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = service.pause(
            masterId,
            ModerateMasterDto(ModerationRejectionCategory.OTHER, "мастер перегружен"),
            actor, request,
        )

        assertEquals(MasterModerationStatus.PAUSED, m.moderationStatus)
        assertEquals("PAUSED", dto.moderationStatus)
        assertEquals("мастер перегружен", m.moderationReasonNote)
        // A pause must NOT touch bookings (softer than block).
        verify(bookingRepository, never()).findFutureNonTerminalBookingIdsByMaster(any(), any(), any())
        verify(bookingLifecycleCommandService, never()).adminCancelBookingInNewTx(any(), any(), any())
        verify(notificationService).notifyMasterProfilePaused(12345L, "мастер перегружен")
    }

    @Test
    fun `pause on a non-APPROVED profile is a 409`() {
        val m = master(MasterModerationStatus.PENDING)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        assertThrows(BusinessRuleException::class.java) {
            service.pause(masterId, ModerateMasterDto(ModerationRejectionCategory.OTHER, "note"), actor, request)
        }
        verify(masterRepository, never()).save(any())
    }

    @Test
    fun `unpause transitions PAUSED to APPROVED clearing reason and notifying`() {
        val m = master(MasterModerationStatus.PAUSED).apply {
            moderationReasonCategory = ModerationRejectionCategory.OTHER
            moderationReasonNote = "paused note"
        }
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = service.unpause(masterId, actor, request)

        assertEquals(MasterModerationStatus.APPROVED, m.moderationStatus)
        assertNull(m.moderationReasonNote)
        assertNull(m.moderationReasonCategory)
        assertEquals("APPROVED", dto.moderationStatus)
        verify(notificationService).notifyMasterProfileUnpaused(12345L)
    }

    @Test
    fun `unpause on a non-PAUSED profile is a 409`() {
        val m = master(MasterModerationStatus.APPROVED)
        whenever(masterRepository.findByIdForUpdate(masterId)).thenReturn(Optional.of(m))
        assertThrows(BusinessRuleException::class.java) { service.unpause(masterId, actor, request) }
        verify(masterRepository, never()).save(any())
    }
}
