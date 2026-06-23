package com.qleex.notifications.enums

import com.qleex.retention.enums.SuppressionCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Stage 5 — locks the canonical suppression classification of every
 * NotificationType. If you add a new value, classify it here too — the
 * default branch in [expectedTier] will throw and fail the test loudly.
 *
 * Tier rules (see [NotificationType] KDoc):
 *  - T1: isSuppressible=false (transactional / support tickets)
 *  - T2: isSuppressible=true + canSuppressByQuietHours=false (near-transactional)
 *  - T3: isSuppressible=true + canSuppressByQuietHours=true (marketing / soft)
 *
 * Reviewer-critical assertions (do NOT relax):
 *  - REMINDER_24H must NOT be suppressible by quiet hours and must NOT be
 *    routed through REBOOK_REMINDERS opt-out. Silent drop would cause
 *    no-shows; category coupling would link rebook-marketing opt-out to
 *    appointment reminders.
 *  - WAITLIST_AVAILABLE same logic — user explicitly joined; silent drop
 *    means a lost slot.
 */
class NotificationTypeClassificationTest {

    private enum class Tier { T1, T2, T3 }

    private fun expectedTier(type: NotificationType): Tier = when (type) {
        NotificationType.BOOKING_CREATED,
        NotificationType.BOOKING_CONFIRMED,
        NotificationType.BOOKING_CANCELLED,
        NotificationType.BOOKING_COMPLETED,
        NotificationType.BOOKING_NO_SHOW,
        NotificationType.BOOKING_RESCHEDULED,
        NotificationType.AUTO_NO_SHOW,
        NotificationType.AUTO_COMPLETED,
        NotificationType.REMINDER_1H,
        NotificationType.TICKET_REPLY_ADDED,
        NotificationType.TICKET_RESOLVED,
        NotificationType.TICKET_REOPENED -> Tier.T1

        NotificationType.REMINDER_24H,
        NotificationType.WAITLIST_AVAILABLE,
        NotificationType.CHAT_MESSAGE -> Tier.T2

        NotificationType.REVIEW_CREATED,
        NotificationType.REVIEW_REPLY,
        NotificationType.TIP_RECEIVED,
        NotificationType.LOW_STOCK,
        NotificationType.REBOOK_REMINDER,
        NotificationType.REVIEW_REQUEST -> Tier.T3
    }

    @Test
    fun `every type has a tier and classification matches`() {
        NotificationType.entries.forEach { type ->
            val tier = expectedTier(type)
            when (tier) {
                Tier.T1 -> {
                    assertEquals(false, type.isSuppressible, "$type must be T1 floor")
                    assertEquals(false, type.canSuppressByQuietHours, "$type T1 must not be quiet-hours-suppressible")
                    assertEquals(null, type.suppressionCategory, "$type T1 must not have a category")
                }
                Tier.T2 -> {
                    assertEquals(true, type.isSuppressible, "$type must be T2 (suppressible)")
                    assertEquals(false, type.canSuppressByQuietHours, "$type T2 must not be quiet-hours-suppressible")
                    assertEquals(null, type.suppressionCategory, "$type T2 must not have a category")
                }
                Tier.T3 -> {
                    assertEquals(true, type.isSuppressible, "$type must be T3 (suppressible)")
                    assertEquals(true, type.canSuppressByQuietHours, "$type T3 must be quiet-hours-suppressible")
                    // category may be null for soft T3 (REVIEW_*, TIP_RECEIVED)
                }
            }
        }
    }

    @Test
    fun `REMINDER_24H is not routed through REBOOK_REMINDERS opt-out`() {
        // Reviewer iteration-1 HIGH: prevents appointment-reminder drop via
        // rebook-marketing opt-out and vice-versa.
        assertEquals(null, NotificationType.REMINDER_24H.suppressionCategory)
    }

    @Test
    fun `REMINDER_24H is not suppressible by quiet hours`() {
        // Reviewer iteration-1 HIGH: prevents silent drop → no-show.
        assertEquals(false, NotificationType.REMINDER_24H.canSuppressByQuietHours)
    }

    @Test
    fun `WAITLIST_AVAILABLE is not suppressible by quiet hours`() {
        // Reviewer iteration-1 MEDIUM: user explicitly joined; silent drop
        // means a lost slot.
        assertEquals(false, NotificationType.WAITLIST_AVAILABLE.canSuppressByQuietHours)
    }

    @Test
    fun `REBOOK_REMINDER is the only type routed through REBOOK_REMINDERS category`() {
        val byCategory = NotificationType.entries.filter {
            it.suppressionCategory == SuppressionCategory.REBOOK_REMINDERS
        }
        assertEquals(listOf(NotificationType.REBOOK_REMINDER), byCategory)
    }

    @Test
    fun `CHAT_MESSAGE is real-time (not quiet-hours suppressible)`() {
        assertEquals(false, NotificationType.CHAT_MESSAGE.canSuppressByQuietHours)
    }
}
