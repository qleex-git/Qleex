package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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

class MasterReviewRequestServiceTest {

    private val bookingRepository: BookingRepository = mock()
    private val masterProfileRepository: MasterProfileRepository = mock()
    private val reviewRepository: ReviewRepository = mock()
    private val dispatchService: NotificationDispatchService = mock()
    private val notificationService: NotificationService = mock()
    private val publisher: ReviewRequestPublisher = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now = Instant.parse("2026-03-22T14:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val service = MasterReviewRequestService(
        bookingRepository, masterProfileRepository, reviewRepository,
        dispatchService, notificationService, publisher, meterRegistry, clock,
    )

    private val masterUserId = UUID.randomUUID()
    private val masterProfileId = UUID.randomUUID()
    private val clientUserId = UUID.randomUUID()
    private val bookingId = UUID.randomUUID()

    private fun setId(entity: Any, id: UUID) {
        val f = entity.javaClass.getDeclaredField("id"); f.isAccessible = true; f.set(entity, id)
    }

    private fun masterUser() = testUser(id = masterUserId, role = Role.MASTER)

    private fun booking(
        status: BookingStatus = BookingStatus.COMPLETED,
        telegram: Long? = 200L,
        sentAt: Instant? = null,
    ): Booking {
        val mUser = masterUser()
        val master = MasterTestFixtures.masterProfile(user = mUser, timezone = "Europe/Moscow", id = masterProfileId)
        val svc = MasterTestFixtures.masterService(master = master, id = UUID.randomUUID())
        val client = testUser(id = clientUserId, role = Role.CLIENT, name = "Client", telegramClientChatId = telegram)
        val b = Booking(
            client = client, master = master, service = svc,
            startsAt = Instant.parse("2026-03-20T10:00:00Z"), endsAt = Instant.parse("2026-03-20T11:00:00Z"),
            status = status, servicePriceSnapshotKopecks = 200000, depositPercentSnapshot = 20,
        ).apply { reviewRequestSentAt = sentAt }
        setId(b, bookingId)
        return b
    }

    private fun stubOwned(b: Booking) {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(b.master)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(b))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
    }

    @Test
    fun `SEND delivers the prompt and marks handled`() {
        val b = booking()
        stubOwned(b)
        whenever(dispatchService.shouldDispatch(eq(clientUserId), eq(NotificationType.REVIEW_REQUEST), eq(NotificationChannel.TELEGRAM)))
            .thenReturn(NotificationDispatchService.Decision.SEND)

        val result = service.requestReview(masterUser(), bookingId)

        assertEquals("SENT", result.status)
        verify(publisher).markHandled(bookingId, now)
        verify(notificationService).notifyClientReviewRequest(any())
    }

    @Test
    fun `quiet hours queues without sending (scheduler retries)`() {
        val b = booking()
        stubOwned(b)
        whenever(dispatchService.shouldDispatch(any(), any(), any()))
            .thenReturn(NotificationDispatchService.Decision.DROP_QUIET_HOURS)

        val result = service.requestReview(masterUser(), bookingId)

        assertEquals("QUEUED", result.status)
        verify(publisher, never()).markHandled(any(), any())
        verify(notificationService, never()).notifyClientReviewRequest(any())
    }

    @Test
    fun `opted-out client rejects with a clear error`() {
        val b = booking()
        stubOwned(b)
        whenever(dispatchService.shouldDispatch(any(), any(), any()))
            .thenReturn(NotificationDispatchService.Decision.DROP_CATEGORY_OPT_OUT)
        assertThrows<BusinessRuleException> { service.requestReview(masterUser(), bookingId) }
        verify(notificationService, never()).notifyClientReviewRequest(any())
    }

    @Test
    fun `another master's booking is hidden (ownership)`() {
        val b = booking()
        // Caller resolves to a DIFFERENT master profile than the booking's owner.
        val otherProfile = MasterTestFixtures.masterProfile(user = masterUser(), id = UUID.randomUUID())
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(otherProfile)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(b))
        assertThrows<com.qleex.common.exception.NotFoundException> { service.requestReview(masterUser(), bookingId) }
        verify(notificationService, never()).notifyClientReviewRequest(any())
    }

    @Test
    fun `non-completed booking is rejected`() {
        val b = booking(status = BookingStatus.CONFIRMED)
        stubOwned(b)
        assertThrows<BusinessRuleException> { service.requestReview(masterUser(), bookingId) }
    }

    @Test
    fun `existing review is rejected`() {
        val b = booking()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(b.master)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(b))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(true)
        assertThrows<BusinessRuleException> { service.requestReview(masterUser(), bookingId) }
    }

    @Test
    fun `client without Telegram is rejected`() {
        val b = booking(telegram = null)
        stubOwned(b)
        assertThrows<BusinessRuleException> { service.requestReview(masterUser(), bookingId) }
    }

    @Test
    fun `within cooldown is rejected`() {
        val b = booking(sentAt = now.minusSeconds(3600)) // 1h ago < 24h cooldown
        stubOwned(b)
        assertThrows<BusinessRuleException> { service.requestReview(masterUser(), bookingId) }
    }
}
