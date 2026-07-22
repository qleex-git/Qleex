package com.qleex.bookings.intent

import com.qleex.bookings.intent.entity.BookingIntent
import com.qleex.bookings.intent.enums.BookingIntentStatus
import com.qleex.bookings.intent.repository.BookingIntentRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.repository.MasterTimeBlockRepository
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
class AbandonedBookingScheduler(
    private val intentRepository: BookingIntentRepository,
    private val intentService: BookingIntentService,
    private val bookingRepository: BookingRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val outboxService: OutboxService,
    private val executor: ScheduledJobExecutor,
    private val redisTemplate: StringRedisTemplate,
    private val suppressionRepository: NotificationCategoryOptOutRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.scheduler.abandoned-booking-delay:300000}")
    fun processAbandoned() {
        executor.execute(
            JobConfig(
                name = "abandoned-booking",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.LIFECYCLE,
                batchSize = 100,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val cutoff = Instant.now(clock).minus(Duration.ofMinutes(30))
            val candidates = intentRepository.findByStatusAndCreatedAtBefore(
                BookingIntentStatus.ACTIVE, cutoff, PageRequest.of(0, 100)
            )
            var sent = 0
            val toExpire = mutableListOf<BookingIntent>()

            for (intent in candidates) {
                if (intent.notificationAttempts >= 1) continue

                // Suppression
                if (suppressionRepository.existsByUserIdAndCategory(intent.client.id!!, SuppressionCategory.ABANDONED_BOOKING)) continue

                // Daily cap: 3 per client per local date
                val localDate = Instant.now(clock).atZone(ZoneId.of(intent.master.timezone)).toLocalDate()
                val capKey = "abandoned-recovery:${intent.client.id}:$localDate"
                val count = redisTemplate.opsForValue().get(capKey)?.toLongOrNull() ?: 0
                if (count >= 3) continue

                // Slot availability (lightweight check)
                val endAt = intent.desiredStart.plusSeconds(intent.service.durationMinutes * 60L)
                val hasBookingOverlap = bookingRepository.countPersonalActiveBookingsForMasterOverlapping(
                    intent.master.id!!, intent.desiredStart, endAt
                ) > 0
                val hasBlockOverlap = timeBlockRepository.existsOverlapping(
                    intent.master.id!!, intent.desiredStart, endAt
                )

                if (hasBookingOverlap || hasBlockOverlap) {
                    toExpire.add(intent)
                    continue
                }

                // Claim for notification
                if (!intentService.claimForNotification(intent)) continue

                // Publish event
                val data = AbandonedBookingRecoveryEventData(
                    clientId = intent.client.id!!,
                    clientChatId = intent.client.telegramClientChatId,
                    masterName = intent.master.displayName,
                    masterSlug = intent.master.slug,
                    serviceName = intent.service.name,
                    desiredStart = intent.desiredStart,
                    masterTimezone = intent.master.timezone,
                    intentId = intent.id!!,
                    masterId = intent.master.id!!,
                    serviceId = intent.service.id!!,
                )
                outboxService.publish(DomainEvent.AbandonedBookingRecovery(intent.id!!, data))

                // Increment daily cap
                val capCount = redisTemplate.opsForValue().increment(capKey)
                if (capCount == 1L) redisTemplate.expire(capKey, Duration.ofHours(24))
                sent++
            }

            if (toExpire.isNotEmpty()) intentService.expireBatch(toExpire)
            if (sent > 0) log.info("abandoned_booking: sent {} recovery notifications", sent)
        }
    }

    @Scheduled(cron = "0 0 5 * * *")
    fun cleanupStale() {
        executor.execute(
            JobConfig(
                name = "abandoned-booking-cleanup",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val cutoff = Instant.now(clock).minus(Duration.ofHours(24))
            val stale = intentRepository.findStaleOpen(
                listOf(BookingIntentStatus.ACTIVE, BookingIntentStatus.NOTIFIED), cutoff,
                PageRequest.of(0, 200),
            )
            if (stale.isNotEmpty()) {
                intentService.expireBatch(stale)
                log.info("abandoned_booking_cleanup: expired {} stale intents", stale.size)
            }
        }
    }
}
