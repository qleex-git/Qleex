package com.qleex.bot

import com.qleex.bookings.BookingNumberFormatter
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DailySummaryBookingItem
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

@Component
class DailySummaryScheduler(
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val outboxService: OutboxService,
    private val executor: ScheduledJobExecutor,
    private val redisTemplate: StringRedisTemplate,
    private val suppressionRepository: NotificationCategoryOptOutRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.scheduler.daily-summary-delay:300000}")
    fun sendDailySummaries() {
        executor.execute(
            JobConfig(
                name = "daily-summary",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 100, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            processAllMasters()
        }
    }

    private fun processAllMasters() {
        var sent = 0
        var page = 0
        val pageSize = 100
        // Hoist clock read outside the per-master loop. The whole sweep runs in a few
        // seconds; using one snapshot keeps timezone evaluation consistent across
        // masters and avoids 1k+ system clock reads per tick.
        val now = Instant.now(clock)

        while (true) {
            val batch = masterProfileRepository.findAllByIsActiveTrue(PageRequest.of(page, pageSize))
            if (batch.isEmpty) break

            for (master in batch) {
                sent += processMaster(master, now)
            }
            if (!batch.hasNext()) break
            page++
        }

        if (sent > 0) log.info("daily_summary: sent {} summaries", sent)
    }

    private fun processMaster(master: com.qleex.masters.entity.MasterProfile, now: Instant): Int {
        val zone = try { ZoneId.of(master.timezone) } catch (_: Exception) { return 0 }
        val localNow = now.atZone(zone)
        val localTime = localNow.toLocalTime()

        // Send window: 07:00 — 07:04
        if (localTime.hour != 7 || localTime.minute > 4) return 0

        val today = localNow.toLocalDate()

        // Suppression check FIRST — before consuming the idempotency token. If we
        // claim the token while opted-out, an opt-out toggle later in the same day
        // would not deliver a summary because the key is already set.
        if (suppressionRepository.existsByUserIdAndCategory(master.user.id!!, SuppressionCategory.DAILY_SUMMARY)) return 0

        // Load today's bookings.
        //
        // V86 — deliberately NOT personal-scoped. This is a business digest ("вот твой день"),
        // not an availability read: for a salon owner the salon's whole day IS his day, and
        // employees have no Telegram account of their own to receive a digest — narrowing it
        // would leave those bookings unreported by anyone.
        val dayStart = today.atStartOfDay(zone).toInstant()
        val dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant()
        val bookings = bookingRepository.findNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED
        ).filter { it.status in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED) }
            .sortedBy { it.startsAt }

        if (bookings.isEmpty()) return 0

        val idempotencyKey = "daily-summary:${master.id}:$today"
        // Atomic idempotency: setIfAbsent returns false if already set. Acquired only
        // after suppression + bookings checks pass, so a no-op for those reasons does
        // not burn the daily slot.
        val isNew = redisTemplate.opsForValue().setIfAbsent(idempotencyKey, "1", Duration.ofHours(24))
        if (isNew != true) return 0

        val items = bookings.map { b ->
            DailySummaryBookingItem(
                bookingId = b.id!!,
                bookingNumber = BookingNumberFormatter.format(b.bookingNumber),
                startsAt = b.startsAt,
                serviceName = b.service.name,
                clientName = b.client.name,
                clientRequest = b.clientRequest,
            )
        }

        val data = DailySummaryEventData(
            masterId = master.user.id!!,
            masterChatId = master.user.telegramMasterChatId,
            masterName = master.displayName,
            masterTimezone = master.timezone,
            date = today,
            bookings = items,
            firstBookingStartsAt = bookings.first().startsAt,
            bookingCount = bookings.size,
        )

        outboxService.publish(DomainEvent.DailySummary(master.id!!, data))
        return 1
    }
}
