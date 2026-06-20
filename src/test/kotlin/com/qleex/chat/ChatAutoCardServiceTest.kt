package com.qleex.chat

import com.qleex.chat.entity.BookingChatThread
import com.qleex.chat.enums.ChatMessageVisibility
import com.qleex.chat.enums.ChatSystemAction
import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.dispatch.NotificationDispatchService.Decision
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.retention.enums.SuppressionCategory
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatAutoCardServiceTest {

    @Mock lateinit var chatService: ChatService
    @Mock lateinit var threadRepository: BookingChatThreadRepository
    @Mock lateinit var dispatchService: NotificationDispatchService

    private val meterRegistry = SimpleMeterRegistry()
    private fun service() = ChatAutoCardService(chatService, threadRepository, dispatchService, meterRegistry)

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-0000000000d1")

    private fun postedCount() = meterRegistry.find("chat_autocard_posted").counters().sumOf { it.count() }
    private fun suppressedCount(reason: String) =
        meterRegistry.get("chat_autocard_suppressed").tag("reason", reason).counter().count()

    // ── review card ─────────────────────────────────────────────────────────

    @Test
    fun `review card posts on SEND with CLIENT_ONLY visibility and REVIEW_REQUEST action`() {
        whenever(chatService.postSystemMessageByBookingId(any(), any(), any(), any(), any())).thenReturn(true)
        service().postReviewCard(bookingId, clientId, Decision.SEND)
        verify(chatService).postSystemMessageByBookingId(
            eq(bookingId), any(), eq(ChatMessageVisibility.CLIENT_ONLY), any(), eq(ChatSystemAction.REVIEW_REQUEST),
        )
        assertEquals(1.0, postedCount())
    }

    @Test
    fun `review card posts even when the Telegram channel is off (in-app, not a push)`() {
        whenever(chatService.postSystemMessageByBookingId(any(), any(), any(), any(), any())).thenReturn(true)
        service().postReviewCard(bookingId, clientId, Decision.DROP_CHANNEL_OFF)
        verify(chatService).postSystemMessageByBookingId(any(), any(), any(), any(), any())
        assertEquals(1.0, postedCount())
    }

    @Test
    fun `review card is suppressed on category opt-out`() {
        service().postReviewCard(bookingId, clientId, Decision.DROP_CATEGORY_OPT_OUT)
        verify(chatService, never()).postSystemMessageByBookingId(any(), any(), any(), any(), any())
        assertEquals(1.0, suppressedCount("optout"))
    }

    @Test
    fun `review card is suppressed during quiet hours`() {
        service().postReviewCard(bookingId, clientId, Decision.DROP_QUIET_HOURS)
        verify(chatService, never()).postSystemMessageByBookingId(any(), any(), any(), any(), any())
        assertEquals(1.0, suppressedCount("quiet_hours"))
    }

    @Test
    fun `review card counts a blocked pair as suppressed-blocked`() {
        whenever(chatService.postSystemMessageByBookingId(any(), any(), any(), any(), any())).thenReturn(false)
        service().postReviewCard(bookingId, clientId, Decision.SEND)
        assertEquals(1.0, suppressedCount("blocked"))
        assertEquals(0.0, postedCount())
    }

    // ── rebook card ─────────────────────────────────────────────────────────

    private fun rebookEvent() = RebookReminderEventData(
        reminderId = UUID.fromString("00000000-0000-0000-0000-0000000000e1"),
        clientId = clientId,
        clientChatId = null,
        clientTimezone = null,
        masterId = UUID.randomUUID(),
        masterProfileId = masterProfileId,
        masterDisplayName = "Анна",
        masterSlug = "anna",
        serviceId = UUID.randomUUID(),
        serviceName = "Маникюр",
        nextSlotAt = null,
        overdueDays = 35,
        masterTimezone = "Europe/Moscow",
        deepLinkUrl = "https://qleex.com/masters/anna",
    )

    @Test
    fun `rebook card resolves the latest pair thread and posts REBOOK card`() {
        whenever(dispatchService.shouldDispatchPolicy(
            eq(clientId), eq(NotificationChannel.TELEGRAM), any(), any(), eq(SuppressionCategory.REBOOK_REMINDERS), any(),
        )).thenReturn(Decision.SEND)
        val thread = org.mockito.kotlin.mock<BookingChatThread>()
        val booking = org.mockito.kotlin.mock<com.qleex.bookings.entity.Booking>()
        whenever(booking.id).thenReturn(bookingId)
        whenever(thread.booking).thenReturn(booking)
        whenever(threadRepository.findLatestForRelationship(eq(clientId), eq(masterProfileId), any()))
            .thenReturn(listOf(thread))
        whenever(chatService.postSystemMessageByBookingId(any(), any(), any(), any(), any())).thenReturn(true)

        service().postRebookCard(rebookEvent())

        verify(chatService).postSystemMessageByBookingId(
            eq(bookingId), any(), eq(ChatMessageVisibility.CLIENT_ONLY), any(), eq(ChatSystemAction.REBOOK),
        )
        assertEquals(1.0, postedCount())
    }

    @Test
    fun `rebook card is skipped (no_thread) when the pair never had a chat thread`() {
        whenever(dispatchService.shouldDispatchPolicy(any(), any(), any(), any(), any(), any())).thenReturn(Decision.SEND)
        whenever(threadRepository.findLatestForRelationship(any(), any(), any())).thenReturn(emptyList())

        service().postRebookCard(rebookEvent())

        verify(chatService, never()).postSystemMessageByBookingId(any(), any(), any(), any(), any())
        assertEquals(1.0, suppressedCount("no_thread"))
    }

    @Test
    fun `rebook card is suppressed on opt-out without touching the thread repo`() {
        whenever(dispatchService.shouldDispatchPolicy(any(), any(), any(), any(), any(), any()))
            .thenReturn(Decision.DROP_CATEGORY_OPT_OUT)

        service().postRebookCard(rebookEvent())

        verify(threadRepository, never()).findLatestForRelationship(any(), any(), any())
        verify(chatService, never()).postSystemMessageByBookingId(any(), any(), any(), any(), any())
        assertEquals(1.0, suppressedCount("optout"))
    }
}
