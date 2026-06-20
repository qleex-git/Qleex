package com.qleex.bot

import com.qleex.bot.dto.toNotificationData
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import com.qleex.reviews.ReviewPolicy
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Post-visit "how was your visit?" review prompt (C1).
 *
 * Backlog-safe by design: selection has NO hard lower time bound beyond the
 * review window itself, so a multi-hour scheduler outage doesn't silently lose
 * requests — bookings are picked up after recovery (they only drop out once
 * `review_request_sent_at` is set or the 30-day window closes).
 *
 * Idempotency keyed on delivery, not selection (reviewer guardrail): the dispatch
 * decision is inspected per booking —
 *   - SEND               → deliver, then mark handled
 *   - DROP_CHANNEL_OFF / DROP_CATEGORY_OPT_OUT → mark handled (terminal: user
 *     doesn't want it, stop selecting)
 *   - DROP_QUIET_HOURS   → leave `review_request_sent_at` NULL so the next tick
 *     retries once the quiet window passes (never marked-but-not-delivered).
 *
 * Multi-instance safe: [ScheduledJobExecutor] runs the job under a singleton
 * distributed lock, so a second replica is skipped (no double-send).
 */
@Component
class ReviewRequestScheduler(
    private val bookingRepository: com.qleex.bookings.repository.BookingRepository,
    private val notificationService: NotificationService,
    private val dispatchService: NotificationDispatchService,
    private val publisher: ReviewRequestPublisher,
    private val chatAutoCardService: com.qleex.chat.ChatAutoCardService,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        // Per-tick cap — bounds heap after an outage backlog; the scheduler re-runs
        // every ~10 min so the backlog drains deterministically within the 30d window.
        const val QUERY_LIMIT = 200

        // Grace after completion before we ask — don't ping mid-visit / right as the
        // master taps "complete".
        val GRACE: Duration = Duration.ofHours(2)
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.review-request-delay:600000}")
    fun sendReviewRequests() {
        executor.execute(
            JobConfig(
                name = "review-request",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = QUERY_LIMIT,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val now = Instant.now(clock)
            // windowStart = now - 30d (review window); windowEnd = now - 2h (grace).
            val windowStart = now.minus(ReviewPolicy.REVIEW_WINDOW_DAYS, ChronoUnit.DAYS)
            val windowEnd = now.minus(GRACE)

            val bookings = bookingRepository.findNeedingReviewRequest(
                windowStart, windowEnd, PageRequest.of(0, QUERY_LIMIT),
            )
            if (bookings.isEmpty()) return@execute
            if (bookings.size >= QUERY_LIMIT) {
                log.warn("Review-request query hit LIMIT={} — backlog; next tick picks remainder", QUERY_LIMIT)
            }

            var sent = 0
            var suppressed = 0
            var deferred = 0
            var failed = 0
            bookings.forEach { booking ->
                val clientId = booking.client.id ?: return@forEach
                val bookingId = booking.id ?: return@forEach
                // Per-item isolation to honour FailureMode.CONTINUE_PER_ITEM: one bad
                // booking must not abort the rest of the tick. Note the SEND path marks
                // handled BEFORE the send (at-most-once): if markHandled itself throws the
                // row stays NULL and is retried next tick, but if the send throws AFTER a
                // successful markHandled the row stays marked (a rare missed nudge is
                // preferable to a duplicate prompt). Failures are counted either way.
                try {
                    val decision = dispatchService.shouldDispatch(clientId, NotificationType.REVIEW_REQUEST, NotificationChannel.TELEGRAM)
                    // C2: post the in-app review card FIRST — before the Telegram send, which can
                    // throw and abort the item. The card is idempotent + gated internally on the
                    // SAME decision (minus channel-off), so doing it up front never double-posts and
                    // a Telegram failure no longer silently drops the card.
                    runCatching { chatAutoCardService.postReviewCard(bookingId, clientId, decision) }
                        .onFailure { log.warn("Review chat card failed for booking {}: {}", bookingId, it.message) }
                    when (decision) {
                        NotificationDispatchService.Decision.SEND -> {
                            // Mark handled BEFORE sending (at-most-once): notifyClientReviewRequest
                            // is a direct Telegram send with no per-delivery dedup, so marking AFTER
                            // it would re-send the prompt if markHandled's REQUIRES_NEW commit failed
                            // (or the process died) post-send. A review nudge is low-stakes — a rare
                            // miss is preferable to a duplicate "how was your visit?" message. If
                            // markHandled itself throws, the send never runs and the row stays NULL
                            // → retried next tick.
                            publisher.markHandled(bookingId, now)
                            notificationService.notifyClientReviewRequest(booking.toNotificationData())
                            sent++
                        }
                        NotificationDispatchService.Decision.DROP_CHANNEL_OFF,
                        NotificationDispatchService.Decision.DROP_CATEGORY_OPT_OUT -> {
                            // Terminal — user opted out / disabled the channel. Stop selecting.
                            publisher.markHandled(bookingId, now)
                            suppressed++
                        }
                        NotificationDispatchService.Decision.DROP_QUIET_HOURS -> {
                            // Leave NULL — retry next tick after the quiet window.
                            deferred++
                        }
                    }
                } catch (e: InterruptedException) {
                    // Executor shutdown mid-tick: restore the flag + abort cleanly.
                    Thread.currentThread().interrupt()
                    throw e
                } catch (e: Exception) {
                    failed++
                    // Pass `e` (not e.message) as the last arg so SLF4J appends the stack trace.
                    log.error("Review-request failed for booking {}: {}", bookingId, e.message, e)
                }
            }
            meterRegistry.counter("review_request.sent").increment(sent.toDouble())
            meterRegistry.counter("review_request.suppressed").increment(suppressed.toDouble())
            meterRegistry.counter("review_request.deferred_quiet").increment(deferred.toDouble())
            meterRegistry.counter("review_request.failed").increment(failed.toDouble())
            log.info("Review requests: sent={} suppressed={} deferred(quiet)={} failed={}", sent, suppressed, deferred, failed)
        }
    }
}
