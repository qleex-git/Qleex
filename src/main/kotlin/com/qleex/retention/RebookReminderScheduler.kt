package com.qleex.retention

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.enums.EligibilityResult
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID

@Component
class RebookReminderScheduler(
    private val candidateService: RebookCandidateService,
    private val eligibilityService: RebookEligibilityService,
    private val recommendationService: RebookRecommendationService,
    private val dispatchService: RebookDispatchService,
    private val executor: ScheduledJobExecutor,
    private val userRepository: UserRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val properties: RebookProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 10 * * *", zone = "Europe/Moscow")
    fun run() {
        if (!properties.enabled) return
        executor.execute(
            JobConfig(
                name = "rebook-reminders",
                lockLease = Duration.ofMinutes(30),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) { processAll() }
    }

    private fun processAll() {
        var lastClientId: UUID? = null
        var lastMasterId: UUID? = null
        var totalDispatched = 0
        val sentTodayClientIds = mutableSetOf<UUID>()

        while (totalDispatched < properties.maxPerRun) {
            val candidates = candidateService.fetchPage(lastClientId, lastMasterId)
            if (candidates.isEmpty()) break

            meterRegistry.counter("retention.candidates_fetched").increment(candidates.size.toDouble())
            val last = candidates.last()
            lastClientId = last.getClientId()
            lastMasterId = last.getMasterId()

            for (candidate in candidates) {
                if (totalDispatched >= properties.maxPerRun) break

                val eval = eligibilityService.evaluate(candidate, sentTodayClientIds)
                if (eval.result != EligibilityResult.ELIGIBLE) {
                    meterRegistry.counter("retention.skipped", "reason", eval.result.name).increment()
                    continue
                }

                val recommendation = recommendationService.recommend(candidate)
                val user = userRepository.findById(candidate.getClientId()).orElse(null) ?: continue
                val master = masterProfileRepository.findById(candidate.getMasterProfileId()).orElse(null) ?: continue

                try {
                    dispatchService.dispatch(user, master, eval, recommendation, candidate)
                    sentTodayClientIds.add(candidate.getClientId())
                    totalDispatched++
                } catch (e: Exception) {
                    log.error("Failed to dispatch rebook reminder for client={} master={}: {}",
                        candidate.getClientId(), candidate.getMasterProfileId(), e.message)
                }
            }
        }

        meterRegistry.counter("retention.run_total").increment(totalDispatched.toDouble())
        log.info("Rebook scheduler: dispatched {} reminders", totalDispatched)
    }
}
