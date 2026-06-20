package com.qleex.chat

import com.qleex.chat.enums.ChatMessageVisibility
import com.qleex.chat.enums.ChatSystemAction
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.dispatch.NotificationDispatchService.Decision
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.retention.enums.SuppressionCategory
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * C2 — client-facing chat auto-cards posted by reusing the EXISTING review-request and
 * rebook-reminder pipelines (no new schedulers). These silent SYSTEM cards bypass
 * [NotificationDispatchService] (they don't go through the notification fan-out), so this
 * service re-checks the recipient's suppression EXPLICITLY before posting — otherwise an
 * opted-out / quiet-hours client would still get spammed.
 *
 * Gate semantics: a card is an IN-APP artefact, so a TELEGRAM channel-off must NOT suppress
 * it — only a category opt-out ([SuppressionCategory.REVIEW_REQUESTS] / [SuppressionCategory.REBOOK_REMINDERS])
 * or an active quiet-hours window does. The pair-block gate lives one layer down in
 * [ChatService.postSystemMessage] (returns null → counted as `blocked`).
 *
 * Idempotency: deterministic per-source clientMessageId, backed by the
 * (thread_id, client_message_id) unique constraint — safe under outbox / scheduler retries.
 */
@Service
class ChatAutoCardService(
    private val chatService: ChatService,
    private val threadRepository: BookingChatThreadRepository,
    private val dispatchService: NotificationDispatchService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(ChatAutoCardService::class.java)

    /**
     * Post the post-visit "leave a review" card. The caller ([ReviewRequestScheduler]) already
     * computed [decision] for the Telegram nudge — we reuse it so the card follows the same
     * opt-out / quiet-hours gating (minus channel-off). Quiet-hours → no card this tick; the
     * scheduler leaves the booking unmarked and retries, so the card posts on a later tick.
     */
    fun postReviewCard(bookingId: UUID, clientId: UUID, decision: Decision) {
        suppressReason(decision)?.let { reason -> suppressed(reason); return }
        val cmid = UUID.nameUUIDFromBytes("chat-autocard:review:$bookingId".toByteArray())
        val posted = chatService.postSystemMessageByBookingId(
            bookingId, REVIEW_TEXT, ChatMessageVisibility.CLIENT_ONLY, cmid, ChatSystemAction.REVIEW_REQUEST,
        )
        record(posted, "review")
    }

    /**
     * Post the "time to rebook" card from a REBOOK_REMINDER outbox event. The reminder targets a
     * (client, master) relationship rather than a booking, so the nudge lands in the thread of
     * their most recent shared booking; if they never chatted there's no thread → skip.
     */
    fun postRebookCard(event: RebookReminderEventData) {
        val decision = dispatchService.shouldDispatchPolicy(
            userId = event.clientId,
            channel = NotificationChannel.TELEGRAM,
            isSuppressible = true,
            canSuppressByQuietHours = true,
            suppressionCategory = SuppressionCategory.REBOOK_REMINDERS,
            typeLabel = "REBOOK_REMINDER",
        )
        suppressReason(decision)?.let { reason -> suppressed(reason); return }

        val thread = threadRepository
            .findLatestForRelationship(event.clientId, event.masterProfileId, PageRequest.of(0, 1))
            .firstOrNull()
        // Safe without an enclosing @Transactional: booking_id FK is on booking_chat_threads (the
        // owning side), so Hibernate populates the proxy identifier at row hydration — reading
        // `.id` returns the FK value without triggering a SELECT (no LazyInitializationException).
        val bookingId = thread?.booking?.id
        if (bookingId == null) {
            suppressed("no_thread")
            return
        }
        val cmid = UUID.nameUUIDFromBytes("chat-autocard:rebook:${event.reminderId}".toByteArray())
        val text = "💆 Пора повторить ${event.serviceName ?: "процедуру"}? Запишитесь снова."
        val posted = chatService.postSystemMessageByBookingId(
            bookingId, text, ChatMessageVisibility.CLIENT_ONLY, cmid, ChatSystemAction.REBOOK,
        )
        record(posted, "rebook")
    }

    /** Suppress only on category opt-out / quiet-hours; a channel-off doesn't gate an in-app card. */
    private fun suppressReason(decision: Decision): String? = when (decision) {
        Decision.DROP_CATEGORY_OPT_OUT -> "optout"
        Decision.DROP_QUIET_HOURS -> "quiet_hours"
        Decision.SEND, Decision.DROP_CHANNEL_OFF -> null
    }

    private fun record(posted: Boolean, type: String) {
        if (posted) {
            meterRegistry.counter("chat_autocard_posted", "type", type).increment()
        } else {
            // postSystemMessageByBookingId returns false when the pair is blocked or the booking is gone.
            meterRegistry.counter("chat_autocard_suppressed", "reason", "blocked").increment()
        }
    }

    private fun suppressed(reason: String) {
        meterRegistry.counter("chat_autocard_suppressed", "reason", reason).increment()
    }

    private companion object {
        const val REVIEW_TEXT = "⭐ Как прошёл визит? Поделитесь впечатлением — оставьте отзыв мастеру."
    }
}
