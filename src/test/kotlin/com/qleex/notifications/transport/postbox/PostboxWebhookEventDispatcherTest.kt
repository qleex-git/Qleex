package com.qleex.notifications.transport.postbox

import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.engagement.EmailEngagementService
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

/**
 * Unit-level coverage for [PostboxWebhookEventDispatcher] specifically against the
 * **Postbox** event-notification shape (top-level `eventId`, `mail.identityId`, no
 * SES-only fields like `feedbackId` / `sourceArn` / `tags`). Audit-2026-05-09 Phase 7
 * finding: the original `extractFailureReason` was tested only against SES Firehose-style
 * payloads, leaving room for silent failure if Postbox's actual shape diverged.
 */
@ExtendWith(MockitoExtension::class)
class PostboxWebhookEventDispatcherTest {

    private val deliveryRepository: NotificationDeliveryRepository = mock()
    private val dedupRepository: NotificationEmailWebhookDedupRepository = mock()
    private val engagementService: EmailEngagementService = mock()
    private val suppressionService: EmailSuppressionService = mock()

    private lateinit var dispatcher: PostboxWebhookEventDispatcher

    @BeforeEach
    fun setUp() {
        dispatcher = PostboxWebhookEventDispatcher(
            deliveryRepository, dedupRepository, engagementService, suppressionService,
        )
    }

    private fun delivery(messageId: String): NotificationDelivery {
        val user = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"))
        return NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = "BOOKING_CREATED",
            recipient = "user@example.com",
            id = UUID.randomUUID(),
        ).also { it.providerMessageId = messageId }
    }

    @Test
    fun `Bounce permanent on Postbox-shape payload sets PERMANENT and persists diagnosticCode`() {
        val messageId = "postbox-msg-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        val body = PostboxWebhookFixtures.bouncePermanent(providerMessageId = messageId)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        val saved = argumentCaptor<NotificationDelivery>()
        verify(deliveryRepository).save(saved.capture())
        assertEquals(DeliveryStatus.FAILED, saved.firstValue.status)
        assertEquals(FailureClass.PERMANENT, saved.firstValue.failureClass)
        assertNotNull(saved.firstValue.failedAt)
        // Postbox shape: bounce.bouncedRecipients[0].diagnosticCode (same path as SES).
        // Test pins the exact SMTP RFC 3463 status string from the fixture.
        assertTrue(
            saved.firstValue.errorMessage!!.startsWith("smtp; 550 5.1.1"),
            "expected diagnosticCode to be persisted as errorMessage, got: ${saved.firstValue.errorMessage}",
        )
    }

    @Test
    fun `Complaint on Postbox-shape payload sets PERMANENT and references complainedRecipients`() {
        val messageId = "postbox-msg-003"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        val body = PostboxWebhookFixtures.complaint(
            providerMessageId = messageId,
            recipientEmail = "spamflagger@example.com",
        )

        dispatcher.dispatch(
            eventKey = "$messageId:Complaint:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Complaint",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        val saved = argumentCaptor<NotificationDelivery>()
        verify(deliveryRepository).save(saved.capture())
        assertEquals(DeliveryStatus.FAILED, saved.firstValue.status)
        assertEquals(FailureClass.PERMANENT, saved.firstValue.failureClass)
        // extractFailureReason path: complaint.complainedRecipients[0].emailAddress.
        assertTrue(
            saved.firstValue.errorMessage!!.contains("spamflagger@example.com"),
            "expected complainedRecipients email in errorMessage, got: ${saved.firstValue.errorMessage}",
        )
    }

    @Test
    fun `Bounce with unknown providerMessageId is logged and ignored without crash`() {
        val messageId = "postbox-msg-unknown"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(null)

        val body = PostboxWebhookFixtures.bouncePermanent(providerMessageId = messageId)

        // Must not throw — row may have been retention-deleted; bridge keeps replaying for ≤7d.
        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        verify(deliveryRepository, org.mockito.kotlin.never()).save(any())
    }

    @Test
    fun `Delivery on Postbox-shape payload refreshes sentAt for SENT row`() {
        // Per markDelivered: only stamps sentAt when row is currently SENT. The semantics
        // are "Postbox accepted" → "recipient MX accepted" — a richer timestamp on the same
        // SENT state. PENDING → DELIVERED would be weird (we never saw the original SENT)
        // and is intentionally a no-op (see "Delivery on PENDING row" below).
        val messageId = "postbox-msg-004"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId).also { it.status = DeliveryStatus.SENT }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        val saved = argumentCaptor<NotificationDelivery>()
        verify(deliveryRepository).save(saved.capture())
        assertEquals(DeliveryStatus.SENT, saved.firstValue.status)
        // sentAt updated to a recent instant (markDelivered uses Instant.now()).
        assertNotNull(saved.firstValue.sentAt)
    }

    @Test
    fun `Delivery on PENDING row is a no-op (no save)`() {
        // Late Delivery on a row that didn't reach SENT means we never saw the original
        // SES SendEmail success — refusing to flip avoids overwriting failed/retry state.
        val messageId = "postbox-msg-004"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId).also { it.status = DeliveryStatus.PENDING }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        verify(deliveryRepository, org.mockito.kotlin.never()).save(any())
    }

    @Test
    fun `Bounce Permanent records hard-bounce suppression for every bouncedRecipient`() {
        val messageId = "postbox-msg-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(delivery(messageId))

        val body = PostboxWebhookFixtures.bouncePermanent(
            providerMessageId = messageId,
            recipientEmail = "user@example.com",
        )

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        // Per Postbox-shape: bounce.bouncedRecipients[].emailAddress + bounce.bounceSubType.
        verify(suppressionService).recordHardBounce(
            email = eq("user@example.com"),
            bounceSubtype = eq("Undetermined"),
            sourceMessageId = eq(messageId),
        )
    }

    @Test
    fun `Bounce Transient does NOT record suppression (mailbox full resolves itself)`() {
        val messageId = "postbox-msg-002"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(delivery(messageId))

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bounceTransient(providerMessageId = messageId),
        )

        verify(suppressionService, org.mockito.kotlin.never()).recordHardBounce(any(), any(), any())
    }

    @Test
    fun `Complaint records complaint suppression for every complainedRecipient`() {
        val messageId = "postbox-msg-003"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(delivery(messageId))

        dispatcher.dispatch(
            eventKey = "$messageId:Complaint:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Complaint",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.complaint(
                providerMessageId = messageId,
                recipientEmail = "spamflagger@example.com",
            ),
        )

        verify(suppressionService).recordComplaint(
            email = eq("spamflagger@example.com"),
            sourceMessageId = eq(messageId),
        )
    }

    @Test
    fun `Bounce Permanent on unknown messageId still records suppression (delivery row optional)`() {
        // Suppression must happen even if we lost the delivery row (retention deletion / out-of-
        // band send). The address is bad regardless of our DB state — refusing future sends is
        // the whole point of the table.
        val messageId = "postbox-msg-orphan"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(null)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bouncePermanent(
                providerMessageId = messageId,
                recipientEmail = "orphan@example.com",
            ),
        )

        verify(deliveryRepository, org.mockito.kotlin.never()).save(any())
        verify(suppressionService).recordHardBounce(eq("orphan@example.com"), any(), eq(messageId))
    }

    @Test
    fun `dedup row inserted before any state mutation`() {
        val messageId = "postbox-msg-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bouncePermanent(providerMessageId = messageId),
        )

        // Order matters: dedup save first (PK violation aborts the whole tx), state mutation second.
        val inOrder = org.mockito.Mockito.inOrder(dedupRepository, deliveryRepository)
        inOrder.verify(dedupRepository).save(any())
        inOrder.verify(deliveryRepository).save(any())
    }
}
