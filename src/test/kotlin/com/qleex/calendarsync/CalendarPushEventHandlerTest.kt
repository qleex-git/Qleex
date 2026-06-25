package com.qleex.calendarsync

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * Regression guard for the outbox-handler "payload id vs outbox-event id" bug class
 * (mirrors [com.qleex.inventory.InventoryDeductionHandlerTest]). The `handle(...)` 3rd arg
 * is the OUTBOX event UUID — the booking id MUST come from the deserialized payload DTO
 * (BookingNotificationData.bookingId / RescheduleEventData.{old,new}BookingId), never from it.
 *
 * Each happy-path test passes a payload booking id and a DIFFERENT outbox-event id, then asserts
 * the downstream CalendarPushService call carries the PAYLOAD id.
 */
@ExtendWith(MockitoExtension::class)
class CalendarPushEventHandlerTest {

    @Mock lateinit var pushService: CalendarPushService

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    private val objectMapper = ObjectMapper()

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterProfileId = MasterTestFixtures.DEFAULT_MASTER_ID

    private fun handler(enabled: Boolean = true) =
        CalendarPushEventHandler(
            pushService,
            masterProfileRepository,
            CalendarSyncProperties(enabled = enabled),
            objectMapper,
        )

    /** Resolve the master profile by user-id (the handler's first lookup). */
    private fun stubProfile() {
        whenever(masterProfileRepository.findByUserId(masterUserId))
            .thenReturn(MasterTestFixtures.masterProfile(id = masterProfileId))
    }

    private fun confirmedPayload(bookingId: UUID?): String = objectMapper.writeValueAsString(
        BookingNotificationData(
            masterChatId = null,
            clientChatId = null,
            masterId = masterUserId,
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мастер",
            serviceName = "Маникюр",
            startsAt = Instant.parse("2026-06-01T10:00:00Z"),
            endsAt = Instant.parse("2026-06-01T11:00:00Z"),
            clientName = "Анна",
            bookingId = bookingId,
        ),
    )

    private fun reschedulePayload(oldBookingId: UUID, newBookingId: UUID): String = objectMapper.writeValueAsString(
        RescheduleEventData(
            oldBookingId = oldBookingId,
            newBookingId = newBookingId,
            oldStartsAt = Instant.parse("2026-06-01T10:00:00Z"),
            newStartsAt = Instant.parse("2026-06-02T12:00:00Z"),
            oldEndsAt = Instant.parse("2026-06-01T11:00:00Z"),
            newEndsAt = Instant.parse("2026-06-02T13:00:00Z"),
            serviceId = UUID.randomUUID(),
            masterChatId = null,
            clientChatId = null,
            masterId = masterUserId,
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мастер",
            serviceName = "Маникюр",
            masterTimezone = "Europe/Moscow",
            wasRefunded = false,
        ),
    )

    // ---- CONFIRMED: pushes the booking carried in the payload, NOT the outbox event id ----

    @Test
    fun `CONFIRMED pushes the bookingId from the payload, NOT the outbox event id`() {
        stubProfile()
        val bookingId = UUID.randomUUID()
        val outboxEventId = UUID.randomUUID() // distinct generated id — must NOT be used as the booking id

        handler().handle(DomainEventType.BOOKING_CONFIRMED, confirmedPayload(bookingId), outboxEventId)

        verify(pushService).pushBooking(argThat { this.bookingId == bookingId && masterProfileId == this.masterProfileId })
    }

    @Test
    fun `CONFIRMED skips when payload has no bookingId`() {
        stubProfile()

        handler().handle(DomainEventType.BOOKING_CONFIRMED, confirmedPayload(null), UUID.randomUUID())

        verify(pushService, never()).pushBooking(any())
    }

    @Test
    fun `CONFIRMED skips when payload has no endsAt (legacy event)`() {
        stubProfile()
        val payload = objectMapper.writeValueAsString(
            BookingNotificationData(
                masterChatId = null,
                clientChatId = null,
                masterId = masterUserId,
                clientId = UUID.randomUUID(),
                masterDisplayName = "Мастер",
                serviceName = "Маникюр",
                startsAt = Instant.parse("2026-06-01T10:00:00Z"),
                endsAt = null,
                bookingId = UUID.randomUUID(),
            ),
        )

        handler().handle(DomainEventType.BOOKING_CONFIRMED, payload, UUID.randomUUID())

        verify(pushService, never()).pushBooking(any())
    }

    // ---- CANCELLED: removes the booking carried in the payload, NOT the outbox event id ----

    @Test
    fun `CANCELLED removes the bookingId from the payload, NOT the outbox event id`() {
        stubProfile()
        val bookingId = UUID.randomUUID()
        val outboxEventId = UUID.randomUUID()

        handler().handle(DomainEventType.BOOKING_CANCELLED, confirmedPayload(bookingId), outboxEventId)

        verify(pushService).removeBooking(eq(masterProfileId), eq(bookingId))
    }

    @Test
    fun `CANCELLED skips when payload has no bookingId`() {
        stubProfile()

        handler().handle(DomainEventType.BOOKING_CANCELLED, confirmedPayload(null), UUID.randomUUID())

        verify(pushService, never()).removeBooking(any(), any())
    }

    // ---- RESCHEDULED: removes the OLD + pushes the NEW, both from the payload ----

    @Test
    fun `RESCHEDULED removes old and pushes new from the payload, NOT the outbox event id`() {
        stubProfile()
        val oldBookingId = UUID.randomUUID()
        val newBookingId = UUID.randomUUID()
        val outboxEventId = UUID.randomUUID() // matches neither — proves ids come from the payload

        handler().handle(
            DomainEventType.BOOKING_RESCHEDULED,
            reschedulePayload(oldBookingId, newBookingId),
            outboxEventId,
        )

        verify(pushService).removeBooking(eq(masterProfileId), eq(oldBookingId))
        verify(pushService).pushBooking(argThat { this.bookingId == newBookingId && masterProfileId == this.masterProfileId })
    }

    // ---- resolveProfile: falls back to profile-id when user-id lookup misses ----

    @Test
    fun `resolves the master profile by profile-id when the user-id lookup misses`() {
        val bookingId = UUID.randomUUID()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)
        whenever(masterProfileRepository.findById(masterUserId))
            .thenReturn(Optional.of(MasterTestFixtures.masterProfile(id = masterProfileId)))

        handler().handle(DomainEventType.BOOKING_CANCELLED, confirmedPayload(bookingId), UUID.randomUUID())

        verify(pushService).removeBooking(eq(masterProfileId), eq(bookingId))
    }

    @Test
    fun `skips entirely when no master profile resolves`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)
        whenever(masterProfileRepository.findById(masterUserId)).thenReturn(Optional.empty())

        handler().handle(DomainEventType.BOOKING_CONFIRMED, confirmedPayload(UUID.randomUUID()), UUID.randomUUID())

        verify(pushService, never()).pushBooking(any())
    }

    // ---- kill-switch + resilience ----

    @Test
    fun `does nothing when calendarsync is disabled`() {
        handler(enabled = false).handle(
            DomainEventType.BOOKING_CONFIRMED,
            confirmedPayload(UUID.randomUUID()),
            UUID.randomUUID(),
        )

        verify(pushService, never()).pushBooking(any())
        verify(masterProfileRepository, never()).findByUserId(any())
    }

    @Test
    fun `swallows malformed payload without throwing (a calendar must never break a booking)`() {
        handler().handle(DomainEventType.BOOKING_CONFIRMED, "{ not json", UUID.randomUUID())

        verify(pushService, never()).pushBooking(any())
    }
}
