package com.qleex.payments

import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.time.Duration
import java.time.Instant

@OnPaymentsEnabled
class HoldExpiryScheduler(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        // F72: scheduler runs every 15 min (`hold-expiry-delay=900000`); a
        // 60-min margin made the same payment surface in 4 consecutive runs
        // before its hold actually expired, costing 4× redundant T-Bank
        // capture/void calls (idempotent under FOR UPDATE, but still wasted
        // outbound rate). 20 min covers one scheduler cycle plus retry slack.
        val SAFETY_MARGIN: Duration = Duration.ofMinutes(20)
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.hold-expiry-delay:900000}")
    fun checkHoldExpiry() {
        executor.execute(
            JobConfig(
                name = "hold-expiry",
                lockLease = Duration.ofMinutes(14),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 200, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            val now = Instant.now(clock)
            // B10 — pageable bound. SAFETY_MARGIN-window of hold expiries
            // shouldn't unbounded the scheduler under T-Bank degrade.
            val payments = paymentRepository.findAuthorizedExpiringBefore(
                now.plus(SAFETY_MARGIN),
                org.springframework.data.domain.PageRequest.of(0, 500),
            )
            if (payments.isEmpty()) return@execute

            log.info("Found {} AUTHORIZED payments nearing hold expiry", payments.size)
            payments.forEach { payment ->
                val booking = payment.booking
                try {
                    when (booking.status) {
                        BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED -> {
                            paymentService.capturePayment(booking.id!!)
                            log.warn(
                                "Hold nearing expiry (expires_at={}), auto-captured payment {}",
                                payment.holdExpiresAt, payment.id,
                            )
                            meterRegistry.counter("payments.hold_auto_captured").increment()
                        }
                        BookingStatus.CANCELLED -> {
                            paymentService.voidPayment(booking.id!!)
                            log.warn(
                                "Hold nearing expiry but booking cancelled, voided payment {}",
                                payment.id,
                            )
                            meterRegistry.counter("payments.hold_auto_voided").increment()
                        }
                        else -> {
                            log.debug(
                                "Hold expiry: booking {} in status {}, skipping",
                                booking.id, booking.status,
                            )
                        }
                    }
                } catch (e: Exception) {
                    log.error("Hold expiry: failed to process payment {}: {}", payment.id, e.message)
                    meterRegistry.counter("payments.hold_expiry_error").increment()
                }
            }
        }
    }
}
