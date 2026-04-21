package com.qleex.bot

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.PaymentService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Component
class AutoBookingLifecycleScheduler(
    private val bookingRepository: BookingRepository,
    private val outboxService: OutboxService,
    private val executor: ScheduledJobExecutor,
    private val paymentService: PaymentService,
    private val notificationService: NotificationService,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(AutoBookingLifecycleScheduler::class.java)

    companion object {
        const val AUTO_NO_SHOW_DELAY_MINUTES = 30L
        val ARRIVAL_REMINDER_DELAY: Duration = Duration.ofMinutes(30)
        val COMPLETE_REMINDER_DELAY: Duration = Duration.ofMinutes(15)
        val AUTO_COMPLETE_DELAY: Duration = Duration.ofHours(2)

        // Per-tick cap on how many bookings this scheduler pulls into heap
        // for each stage. Matches the ReminderScheduler pattern from batch
        // 6b — after extended downtime the catch-up no longer loads
        // thousands of rows at once; the next tick picks up the remainder.
        private const val LIFECYCLE_QUERY_LIMIT = 500
        private val LIFECYCLE_PAGEABLE = PageRequest.of(0, LIFECYCLE_QUERY_LIMIT)
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.lifecycle-delay:300000}")
    fun runLifecycle() {
        executor.execute(
            JobConfig(
                name = "booking-lifecycle",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.LIFECYCLE,
                batchSize = 200,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            markAutoNoShows()
            sendArrivalReminders()
            sendCompleteReminders()
            autoCompleteFromArrived()
            autoCompleteFromConfirmed()
        }
    }

    /**
     * Auto-marks CONFIRMED bookings past their end time + delay as NO_SHOW.
     *
     * NO outer @Transactional: each booking's status mutation is persisted independently
     * by Spring Data's implicit save() TX. Payment capture (paymentService.executePaymentAction
     * → REQUIRES_NEW) commits on its own. This avoids a torn-write where an outer rollback
     * would leave payment captured but booking status reverted (audit B-BE-MED-7 / re-audit N3).
     */
    fun markAutoNoShows() {
        val now = Instant.now(clock)
        val cutoff = now.minusSeconds(AUTO_NO_SHOW_DELAY_MINUTES * 60)
        val bookings = bookingRepository.findByStatusAndEndsAtBefore(BookingStatus.CONFIRMED, cutoff, LIFECYCLE_PAGEABLE)
        if (bookings.isEmpty()) return
        if (bookings.size >= LIFECYCLE_QUERY_LIMIT) {
            log.warn("auto-no-show query hit LIMIT={} — backlog likely; next tick picks remainder", LIFECYCLE_QUERY_LIMIT)
        }

        log.debug("Auto-marking {} bookings as NO_SHOW", bookings.size)
        bookings.forEach { booking ->
            try {
                markBookingNoShow(booking, now)
            } catch (e: Exception) {
                log.warn("Failed to mark booking {} as NO_SHOW: {}", booking.id, e.message)
                return@forEach
            }

            // Resolve payment action (capture deposit for hold, retain for immediate).
            // Runs outside any outer TX — paymentService uses REQUIRES_NEW internally.
            try {
                val action = paymentService.resolveNoShowAction(booking)
                paymentService.executePaymentAction(booking.id!!, action)
            } catch (e: Exception) {
                log.warn("Payment action failed for auto-no-show booking {}: {}", booking.id, e.message)
            }

            outboxService.publish(DomainEvent.AutoNoShow(booking.id!!, booking.toNotificationData()))
            meterRegistry.counter("bookings.auto_no_show").increment()
        }
    }

    @Transactional
    fun markBookingNoShow(booking: com.qleex.bookings.entity.Booking, now: Instant) {
        booking.status = BookingStatus.NO_SHOW
        booking.updatedAt = now
        booking.noShowAt = now
        bookingRepository.save(booking)
    }

    fun sendArrivalReminders() {
        val now = Instant.now(clock)
        val cutoff = now.minus(ARRIVAL_REMINDER_DELAY)
        val bookings = bookingRepository.findConfirmedNeedingArrivalReminder(cutoff, LIFECYCLE_PAGEABLE)
        if (bookings.isEmpty()) return
        if (bookings.size >= LIFECYCLE_QUERY_LIMIT) {
            log.warn("arrival-reminder query hit LIMIT={} — backlog likely; next tick picks remainder", LIFECYCLE_QUERY_LIMIT)
        }

        log.debug("Sending {} arrival reminders", bookings.size)
        // Per-booking commit (B-BE-MED-6 / N3 pattern): one bot/notification failure must not
        // roll back the marks of the 46 reminders already sent in this tick.
        bookings.forEach { booking ->
            try {
                notificationService.notifyMasterArrivalReminder(booking.toNotificationData())
                markArrivalReminderSent(booking, now)
                meterRegistry.counter("bookings.arrival_reminder_sent").increment()
            } catch (e: Exception) {
                log.warn("Arrival reminder failed for booking {}: {}", booking.id, e.message)
            }
        }
    }

    @Transactional
    fun markArrivalReminderSent(booking: com.qleex.bookings.entity.Booking, now: Instant) {
        booking.arrivedReminderSentAt = now
        bookingRepository.save(booking)
    }

    fun sendCompleteReminders() {
        val now = Instant.now(clock)
        val cutoff = now.minus(COMPLETE_REMINDER_DELAY)
        val bookings = bookingRepository.findArrivedNeedingCompleteReminder(cutoff, LIFECYCLE_PAGEABLE)
        if (bookings.isEmpty()) return
        if (bookings.size >= LIFECYCLE_QUERY_LIMIT) {
            log.warn("complete-reminder query hit LIMIT={} — backlog likely; next tick picks remainder", LIFECYCLE_QUERY_LIMIT)
        }

        log.debug("Sending {} complete reminders", bookings.size)
        bookings.forEach { booking ->
            try {
                notificationService.notifyMasterCompleteReminder(booking.toNotificationData())
                markCompleteReminderSent(booking, now)
                meterRegistry.counter("bookings.complete_reminder_sent").increment()
            } catch (e: Exception) {
                log.warn("Complete reminder failed for booking {}: {}", booking.id, e.message)
            }
        }
    }

    @Transactional
    fun markCompleteReminderSent(booking: com.qleex.bookings.entity.Booking, now: Instant) {
        booking.completeReminderSentAt = now
        bookingRepository.save(booking)
    }

    /**
     * Auto-completes CLIENT_ARRIVED bookings past their arrival + delay.
     *
     * NO outer @Transactional: payment capture (REQUIRES_NEW) commits first; booking mutation
     * commits via Spring Data implicit save() TX. No torn-write between the two (re-audit N3).
     */
    fun autoCompleteFromArrived() {
        val now = Instant.now(clock)
        val cutoff = now.minus(AUTO_COMPLETE_DELAY)
        val bookings = bookingRepository.findArrivedForAutoComplete(cutoff, LIFECYCLE_PAGEABLE)
        if (bookings.isEmpty()) return
        if (bookings.size >= LIFECYCLE_QUERY_LIMIT) {
            log.warn("auto-complete-from-arrived query hit LIMIT={} — backlog likely; next tick picks remainder", LIFECYCLE_QUERY_LIMIT)
        }

        log.debug("Auto-completing {} CLIENT_ARRIVED bookings", bookings.size)
        bookings.forEach { booking ->
            // Retry capture if it failed during autoCompleteFromConfirmed
            try {
                val action = paymentService.resolveArrivalAction(booking)
                paymentService.executePaymentAction(booking.id!!, action)
            } catch (e: Exception) {
                log.warn("Capture retry failed for booking {}, will complete anyway: {}", booking.id, e.message)
            }

            try {
                markBookingCompleted(booking, now)
            } catch (e: Exception) {
                log.warn("Failed to mark booking {} as COMPLETED: {}", booking.id, e.message)
                return@forEach
            }
            outboxService.publish(DomainEvent.AutoCompleted(booking.id!!, booking.toNotificationData()))
            auditService.log("AUTO_COMPLETED", null, "BOOKING", booking.id.toString())
            meterRegistry.counter("bookings.auto_completed", "from", "CLIENT_ARRIVED").increment()
        }
    }

    @Transactional
    fun markBookingCompleted(booking: com.qleex.bookings.entity.Booking, now: Instant) {
        booking.status = BookingStatus.COMPLETED
        booking.completedAt = now
        booking.autoCompletedAt = now
        booking.updatedAt = now
        bookingRepository.save(booking)
    }

    /**
     * Transitions CONFIRMED bookings to CLIENT_ARRIVED and triggers payment capture.
     *
     * Completion to COMPLETED is NOT done here — [autoCompleteFromArrived] handles
     * it on the next scheduler cycle. This avoids a torn-write window where
     * the payment (REQUIRES_NEW) commits but the outer booking TX rolls back.
     */
    fun autoCompleteFromConfirmed() {
        val now = Instant.now(clock)
        val cutoff = now.minus(AUTO_COMPLETE_DELAY)
        val bookings = bookingRepository.findConfirmedForAutoComplete(cutoff, LIFECYCLE_PAGEABLE)
        if (bookings.isEmpty()) return
        if (bookings.size >= LIFECYCLE_QUERY_LIMIT) {
            log.warn("auto-complete-from-confirmed query hit LIMIT={} — backlog likely; next tick picks remainder", LIFECYCLE_QUERY_LIMIT)
        }

        log.debug("Transitioning {} CONFIRMED bookings to CLIENT_ARRIVED", bookings.size)
        bookings.forEach { booking ->
            try {
                transitionToArrived(booking, now)
            } catch (e: Exception) {
                log.warn("Failed to transition booking {} to CLIENT_ARRIVED: {}", booking.id, e.message)
                return@forEach
            }

            try {
                val action = paymentService.resolveArrivalAction(booking)
                paymentService.executePaymentAction(booking.id!!, action)
            } catch (e: Exception) {
                log.warn("Capture failed for booking {}, will retry via autoCompleteFromArrived: {}", booking.id, e.message)
            }

            meterRegistry.counter("bookings.auto_arrived", "from", "CONFIRMED").increment()
        }
    }

    @Transactional
    fun transitionToArrived(booking: com.qleex.bookings.entity.Booking, now: Instant) {
        booking.status = BookingStatus.CLIENT_ARRIVED
        booking.updatedAt = now
        bookingRepository.save(booking)
    }
}
