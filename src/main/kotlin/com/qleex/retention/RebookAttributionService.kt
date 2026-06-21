package com.qleex.retention

import com.qleex.retention.repository.RetentionReminderRepository
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Credits a newly-created booking to the rebook reminder that brought the client back — the missing
 * half of the win-back loop (the cron dispatches reminders; this records which ones converted, so
 * recovered-revenue is measurable). Mirrors BookingIntentService.convertFromBooking /
 * WaitlistService.markBookedIfMatching. Attribution is by (client, master) within a window,
 * independent of the booked service — the nudge's value is the return, not the exact service.
 */
@Service
class RebookAttributionService(
    private val reminderRepository: RetentionReminderRepository,
    private val properties: RebookProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    /**
     * If this client got a DISPATCHED rebook reminder from this master within the attribution window
     * and it hasn't been credited yet, mark it converted to this booking. No-op otherwise. Idempotent:
     * an already-converted reminder is excluded by `convertedBookingId IS NULL`.
     *
     * @param masterId the MasterProfile id (RetentionReminder.master is a MasterProfile, like the
     *   booking-intent/waitlist conversions which also pass master.id).
     */
    @Transactional
    fun markConverted(clientId: UUID, masterId: UUID, bookingId: UUID) {
        val now = Instant.now(clock)
        val windowStart = now.minus(properties.attributionWindowDays.toLong(), ChronoUnit.DAYS)
        val reminder = reminderRepository
            .findAttributable(clientId, masterId, windowStart, PageRequest.of(0, 1))
            .firstOrNull() ?: return
        reminder.convertedBookingId = bookingId
        reminder.convertedAt = now
        reminderRepository.save(reminder)
        meterRegistry.counter("retention.converted", "trigger", reminder.triggerType.name).increment()
    }
}
