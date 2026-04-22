package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.bot.dto.toNotificationData
import com.qleex.clientnotes.ClientNoteRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Component
class ReminderScheduler(
    private val bookingRepository: BookingRepository,
    private val clientNoteRepository: ClientNoteRepository,
    private val outboxService: OutboxService,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(ReminderScheduler::class.java)
    private val activeStatuses = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)

    companion object {
        const val ALERT_MAX = 120
        const val NOTES_MAX = 160
        const val NAME_MAX = 50

        // Per-tick hard cap. Prevents loading 1k+ Booking rows into heap after an outage window;
        // the scheduler re-runs every ~5 min (24h) / ~1 min (1h) so backlog drains deterministically.
        const val REMINDER_QUERY_LIMIT = 500
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.reminder-24h-delay:300000}")
    fun send24hReminders() {
        executor.execute(
            JobConfig(
                name = "reminder-24h",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 500, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            val now = Instant.now(clock)
            val windowStart = now.plusSeconds(23 * 3600L + 55 * 60L)
            val windowEnd = now.plusSeconds(24 * 3600L + 5 * 60L)

            val bookings = bookingRepository.findNeedingReminder24h(
                windowStart, windowEnd, activeStatuses, PageRequest.of(0, REMINDER_QUERY_LIMIT),
            )
            if (bookings.isEmpty()) return@execute
            if (bookings.size >= REMINDER_QUERY_LIMIT) {
                log.warn("24h reminder query hit LIMIT={} — backlog likely; next tick will pick remainder", REMINDER_QUERY_LIMIT)
            }

            log.debug("Sending 24h reminders for {} bookings", bookings.size)
            val enriched = enrichWithCrm(bookings)
            bookings.forEach { booking ->
                val data = enriched[booking.id] ?: run {
                    log.warn("Missing CRM data for booking {}, skipping reminder", booking.id)
                    return@forEach
                }
                publishReminder24h(booking, data, now)
            }
        }
    }

    @Transactional
    fun publishReminder24h(booking: Booking, data: BookingNotificationData, now: Instant) {
        booking.reminder24hSentAt = now
        bookingRepository.save(booking)
        outboxService.publish(DomainEvent.Reminder24h(booking.id!!, data))
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.reminder-1h-delay:60000}")
    fun send1hReminders() {
        executor.execute(
            JobConfig(
                name = "reminder-1h",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 500, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            val now = Instant.now(clock)
            val windowStart = now.plusSeconds(55 * 60L)
            val windowEnd = now.plusSeconds(65 * 60L)

            val bookings = bookingRepository.findNeedingReminder1h(
                windowStart, windowEnd, activeStatuses, PageRequest.of(0, REMINDER_QUERY_LIMIT),
            )
            if (bookings.isEmpty()) return@execute
            if (bookings.size >= REMINDER_QUERY_LIMIT) {
                log.warn("1h reminder query hit LIMIT={} — backlog likely; next tick will pick remainder", REMINDER_QUERY_LIMIT)
            }

            log.debug("Sending 1h reminders for {} bookings", bookings.size)
            val enriched = enrichWithCrm(bookings)
            bookings.forEach { booking ->
                val data = enriched[booking.id] ?: run {
                    log.warn("Missing CRM data for booking {}, skipping reminder", booking.id)
                    return@forEach
                }
                publishReminder1h(booking, data, now)
            }
        }
    }

    @Transactional
    fun publishReminder1h(booking: Booking, data: BookingNotificationData, now: Instant) {
        booking.reminder1hSentAt = now
        bookingRepository.save(booking)
        outboxService.publish(DomainEvent.Reminder1h(booking.id!!, data))
    }

    private fun enrichWithCrm(bookings: List<Booking>): Map<UUID, BookingNotificationData> {
        // Group by master to batch-load CRM data
        val byMaster = bookings.groupBy { it.master.id!! }
        val result = mutableMapOf<UUID, BookingNotificationData>()

        for ((masterId, masterBookings) in byMaster) {
            val clientIds = masterBookings.map { it.client.id!! }.distinct()

            // Batch-load alerts
            val noteMap = clientNoteRepository.findAllByMasterIdAndClientIdIn(masterId, clientIds)
                .associateBy { it.client.id!! }

            // Batch-load last masterNote
            val lastNotes = bookingRepository.findLastMasterNoteByClientIdsAndMaster(clientIds, masterId)
                .associateBy { it.getClientId() }

            for (booking in masterBookings) {
                val data = booking.toNotificationData()
                val cid = booking.client.id!!
                val note = noteMap[cid]
                val lastNote = lastNotes[cid]

                result[booking.id!!] = data.copy(
                    clientAlert = note?.alert?.let { truncate(it, ALERT_MAX) },
                    clientName = booking.client.name?.let { truncate(it, NAME_MAX) },
                    lastVisitNotes = lastNote?.getMasterNote()?.let { truncate(it, NOTES_MAX) },
                )
            }
        }
        return result
    }

    private fun truncate(text: String, maxLen: Int): String =
        if (text.length <= maxLen) text else text.take(maxLen) + "…"
}
