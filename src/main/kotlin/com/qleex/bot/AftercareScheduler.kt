package com.qleex.bot

import com.qleex.bookings.BookingNumberFormatter
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Component
class AftercareScheduler(
    private val bookingRepository: BookingRepository,
    private val bookingServiceItemRepository: BookingServiceItemRepository,
    private val outboxService: OutboxService,
    private val executor: ScheduledJobExecutor,
    private val suppressionRepository: NotificationCategoryOptOutRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.scheduler.aftercare-delay:60000}")
    fun sendAftercare() {
        executor.execute(
            JobConfig(
                name = "aftercare",
                lockLease = Duration.ofSeconds(50),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 200, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            processCompletedBookings()
        }
    }

    @Transactional
    fun processCompletedBookings() {
        val now = Instant.now(clock)
        val windowEnd = now.minus(Duration.ofMinutes(30))
        val windowStart = now.minus(Duration.ofMinutes(35))

        // Per-tick cap so a backlog after downtime does not load thousands of bookings
        // into the JPA session; the next 5-min tick picks up the remainder.
        val bookings = bookingRepository.findNeedingAftercare(
            windowStart, windowEnd,
            org.springframework.data.domain.PageRequest.of(0, 500),
        )
        if (bookings.size >= 500) {
            log.warn("aftercare query hit LIMIT=500 — backlog likely; next tick picks remainder")
        }
        var sent = 0

        for (booking in bookings) {
            // Collect aftercare texts from service items (or primary service)
            val items = bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(booking.id!!)
            val aftercareEntries = if (items.isNotEmpty()) {
                items.mapNotNull { item ->
                    item.service?.aftercareText?.let { text -> item.serviceName to text }
                }
            } else {
                booking.service.aftercareText?.let { listOf(booking.service.name to it) } ?: emptyList()
            }

            // Always mark as sent to prevent re-query
            booking.aftercareSentAt = Instant.now(clock)

            if (aftercareEntries.isEmpty()) continue

            // Check suppression
            if (suppressionRepository.existsByUserIdAndCategory(booking.client.id!!, SuppressionCategory.AFTERCARE_TIPS)) continue

            val content = if (aftercareEntries.size == 1) {
                aftercareEntries.first().second
            } else {
                aftercareEntries.joinToString("\n\n") { (name, text) -> "\uD83D\uDCCB $name:\n$text" }
            }

            val data = AftercareEventData(
                bookingId = booking.id!!,
                bookingNumber = BookingNumberFormatter.format(booking.bookingNumber),
                clientId = booking.client.id!!,
                clientChatId = booking.client.telegramClientChatId,
                clientName = booking.client.name,
                masterName = booking.master.displayName,
                masterTimezone = booking.master.timezone,
                aftercareContent = content,
                serviceName = if (items.size > 1) "${items.size} услуг" else booking.service.name,
            )

            outboxService.publish(DomainEvent.AftercareSent(booking.id!!, data))
            sent++
        }
        if (sent > 0) log.info("aftercare: sent {} aftercare notifications", sent)
    }
}
