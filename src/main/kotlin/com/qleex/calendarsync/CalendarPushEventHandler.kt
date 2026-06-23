package com.qleex.calendarsync

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * T2.2 — bridges the booking lifecycle to the external-calendar PUSH. On confirm → upsert an event; on
 * cancel → delete it; on reschedule → delete the old + upsert the new. Inert unless
 * `app.calendarsync.enabled` (early-returns before any work) and a no-op for masters with no
 * push-capable connected calendar. Failures are logged, never thrown — a calendar being unreachable
 * must never break a booking.
 */
@Component
class CalendarPushEventHandler(
    private val pushService: CalendarPushService,
    private val masterProfileRepository: MasterProfileRepository,
    private val properties: CalendarSyncProperties,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_RESCHEDULED,
    )

    override fun handle(type: DomainEventType, payload: String) { /* 3-arg variant preferred */ }

    // NB: the 3rd arg is the OUTBOX event id (per DomainEventHandler), NOT the booking aggregate id —
    // so the booking id must come from the payload (data.bookingId), never from this.
    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        if (!properties.enabled) return
        try {
            when (type) {
                DomainEventType.BOOKING_CONFIRMED -> onConfirmed(payload)
                DomainEventType.BOOKING_CANCELLED -> onCancelled(payload)
                DomainEventType.BOOKING_RESCHEDULED -> onRescheduled(payload)
                else -> {}
            }
        } catch (e: Exception) {
            log.error("Calendar-push handler failed for {} (outbox {})", type, outboxEventId, e)
        }
    }

    private fun onConfirmed(payload: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        val profile = resolveProfile(data.masterId) ?: return
        val bookingId = data.bookingId ?: return // can't derive a stable external UID without it; skip
        val endsAt = data.endsAt ?: return // legacy event without an end → can't represent; skip
        pushService.pushBooking(
            PushBookingInfo(
                masterProfileId = requireNotNull(profile.id) { "master profile lacks id" },
                bookingId = bookingId,
                startsAt = data.startsAt,
                endsAt = endsAt,
                serviceName = data.serviceName,
                clientName = data.clientName,
            ),
        )
    }

    private fun onCancelled(payload: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        val profile = resolveProfile(data.masterId) ?: return
        val bookingId = data.bookingId ?: return
        pushService.removeBooking(requireNotNull(profile.id) { "master profile lacks id" }, bookingId)
    }

    private fun onRescheduled(payload: String) {
        val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
        val profile = resolveProfile(data.masterId) ?: return
        val masterProfileId = requireNotNull(profile.id) { "master profile lacks id" }
        pushService.removeBooking(masterProfileId, data.oldBookingId)
        pushService.pushBooking(
            PushBookingInfo(
                masterProfileId = masterProfileId,
                bookingId = data.newBookingId,
                startsAt = data.newStartsAt,
                endsAt = data.newEndsAt,
                serviceName = data.serviceName,
                clientName = null, // reschedule payload carries no client name → service-only summary
            ),
        )
    }

    /**
     * The booking events are inconsistent about whether `masterId` is the user id or the profile id
     * (verified across BookingService / RescheduleCommandService), so resolve defensively: user-id
     * first (matches the waitlist handler), then profile-id. A UUID can't match both entities.
     */
    private fun resolveProfile(masterId: UUID): MasterProfile? =
        masterProfileRepository.findByUserId(masterId)
            ?: masterProfileRepository.findById(masterId).orElse(null)
}
