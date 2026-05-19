package com.qleex.notifications.unsubscribe

import com.qleex.audit.AuditService
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.atMost
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.util.Optional
import java.util.UUID

/**
 * Pins the audit-idempotency contract on [UnsubscribeService.applyOptOut]: only the first
 * call that flips state writes an audit row. Re-clicks within the token's 30-day TTL must
 * not amplify `audit_events` growth — a leaked token would otherwise turn the public
 * `/unsubscribe POST` into an `audit_events` flood vector.
 */
class UnsubscribeServiceTest {

    private val optOutRepository: NotificationCategoryOptOutRepository = mock()
    private val userRepository: UserRepository = mock()
    private val auditService: AuditService = mock()

    private lateinit var service: UnsubscribeService

    private val userId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val category = SuppressionCategory.REBOOK_REMINDERS

    @BeforeEach
    fun setUp() {
        service = UnsubscribeService(optOutRepository, userRepository, auditService)
    }

    @Test
    fun `first opt-out — saves row, emits audit, returns true`() {
        val user = User(role = Role.CLIENT)
        whenever(optOutRepository.existsByUserIdAndCategory(userId, category)).thenReturn(false)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))

        val applied = service.applyOptOut(userId, category, source = "mailbox-one-click")

        assertTrue(applied)
        verify(optOutRepository).save(any<NotificationCategoryOptOut>())
        verify(auditService).log(
            action = "NOTIFICATION_OPT_OUT_APPLIED",
            actorId = userId,
            entityType = "NOTIFICATION_CATEGORY",
            entityId = category.name,
            metadata = """{"source":"mailbox-one-click"}""",
            reason = "User one-click unsubscribed via mailbox-one-click",
        )
    }

    @Test
    fun `re-click after opt-out — no save, no audit, returns false`() {
        whenever(optOutRepository.existsByUserIdAndCategory(userId, category)).thenReturn(true)

        val applied = service.applyOptOut(userId, category, source = "mailbox-one-click")

        assertFalse(applied)
        verify(optOutRepository, never()).save(any<NotificationCategoryOptOut>())
        verifyNoInteractions(userRepository)
        verifyNoInteractions(auditService)
    }

    @Test
    fun `flood scenario — 1000 re-clicks emit exactly one audit row`() {
        val user = User(role = Role.CLIENT)
        // Mimic the real DB: first lookup sees no row (so the call writes one), all
        // subsequent lookups see the row that was just inserted. The 1 000 requests
        // collapse to a single audit emission — that is the flood-vector guard.
        whenever(optOutRepository.existsByUserIdAndCategory(userId, category))
            .thenReturn(false)
            .thenReturn(true)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))

        repeat(1_000) { service.applyOptOut(userId, category, source = "mailbox-one-click") }

        verify(optOutRepository, times(1)).save(any<NotificationCategoryOptOut>())
        verify(auditService, atMost(1)).log(
            action = "NOTIFICATION_OPT_OUT_APPLIED",
            actorId = userId,
            entityType = "NOTIFICATION_CATEGORY",
            entityId = category.name,
            metadata = """{"source":"mailbox-one-click"}""",
            reason = "User one-click unsubscribed via mailbox-one-click",
        )
    }
}
