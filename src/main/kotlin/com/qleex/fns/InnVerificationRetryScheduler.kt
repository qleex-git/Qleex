package com.qleex.fns

import com.qleex.masters.repository.MasterProfileRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

/**
 * Re-tries ИНН verification for masters whose previous probe was a
 * TransientFailure (5xx, timeout, 429).
 *
 * Cadence: every 15 minutes.
 *
 * Boundary conditions:
 *  - Per-tick batch capped at 50 — combined with the bounded
 *    `verificationExecutor` (1-2 threads) and ФНС rate limit of 2/min,
 *    this keeps the scheduler well under the rate cap even if every
 *    profile in the batch needs an HTTP call.
 *  - `inn_verify_attempts < 10` — past 10 attempts the row is treated as
 *    permanent failure; admin must intervene (manual override or DaData
 *    fallback in Phase B).
 *  - The scheduler runs **always**, not gated on any feature flag —
 *    a `master_profiles` row with `inn IS NOT NULL AND inn_verified_at IS NULL`
 *    means a customer-facing «ИНН не подтверждён» badge is showing; we
 *    must drain that backlog regardless of payments-flag state.
 */
@Component
class InnVerificationRetryScheduler(
    private val masterProfileRepository: MasterProfileRepository,
    private val verificationService: InnVerificationService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(InnVerificationRetryScheduler::class.java)

    @Scheduled(cron = "0 */15 * * * *")
    fun retryPending() {
        val started = Instant.now(clock)
        val pageable = PageRequest.of(0, BATCH_SIZE)
        val masters = masterProfileRepository.findPendingInnVerification(started, pageable)

        if (masters.isEmpty()) {
            return
        }

        log.info("ИНН verification retry tick — {} pending master(s)", masters.size)

        var ok = 0
        var fail = 0
        for (m in masters) {
            try {
                verificationService.verifyAndPersist(m.id!!)
                ok++
            } catch (e: Exception) {
                log.warn("ИНН verification failed for master {}: {}", m.id, e.message)
                fail++
            }
        }

        meterRegistry.counter("inn_verification.retry.processed", "outcome", "ok").increment(ok.toDouble())
        meterRegistry.counter("inn_verification.retry.processed", "outcome", "fail").increment(fail.toDouble())
    }

    private companion object {
        const val BATCH_SIZE = 50
    }
}
