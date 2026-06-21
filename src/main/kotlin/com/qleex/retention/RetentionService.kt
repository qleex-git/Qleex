package com.qleex.retention

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.query.RetentionRevenueQueries
import com.qleex.audit.AuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.dto.RemindResultDto
import com.qleex.retention.dto.RetentionSummaryDto
import com.qleex.retention.enums.EligibilityResult
import com.qleex.retention.repository.RebookManualCandidateRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Master-facing «Возврат клиентов» surface over the existing automated win-back engine:
 *  - summary: recovered ₽ + counts (RetentionRevenueQueries) + how many at-risk clients are ready to remind.
 *  - remindAll: a one-tap manual win-back to all currently-eligible at-risk clients, reusing the SAME
 *    eligibility → recommendation → dispatch chain as the daily cron (so cooldown / opt-out / quiet-hours
 *    are honored — a manual send can't spam clients or bypass their consent).
 */
@Service
class RetentionService(
    private val masterProfileRepository: MasterProfileRepository,
    private val userRepository: UserRepository,
    private val candidateRepository: RebookManualCandidateRepository,
    private val eligibilityService: RebookEligibilityService,
    private val recommendationService: RebookRecommendationService,
    private val dispatchService: RebookDispatchService,
    private val revenueQueries: RetentionRevenueQueries,
    private val properties: RebookProperties,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional(readOnly = true)
    fun summary(masterUser: User, days: Int): RetentionSummaryDto {
        val master = masterProfileRepository.findByUserId(masterUser.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val period = AnalyticsPeriod.lastNDays(days.toLong())
        val (overdueCutoff, cooldownCutoff) = cutoffs()
        return RetentionSummaryDto(
            periodDays = days,
            recoveredRubles = revenueQueries.recoveredKopecksForMaster(master.id!!, period) / 100,
            recoveredCount = revenueQueries.recoveredCountForMaster(master.id!!, period),
            sentCount = revenueQueries.sentCountForMaster(master.id!!, period),
            atRiskCount = candidateRepository.countCandidatesForMaster(master.id!!, overdueCutoff, cooldownCutoff),
        )
    }

    /**
     * NOT @Transactional: each dispatch (RebookDispatchService is @Transactional REQUIRED) then runs in
     * its own transaction, exactly like the cron's processAll — so one bad client can't roll back the
     * whole batch, and a partial send still commits what succeeded.
     */
    fun remindAll(masterUser: User): RemindResultDto {
        val master = masterProfileRepository.findByUserId(masterUser.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val (overdueCutoff, cooldownCutoff) = cutoffs()
        val candidates = candidateRepository.findCandidatesForMaster(
            master.id!!, overdueCutoff, cooldownCutoff, properties.maxManualBatch,
        )

        var sent = 0
        val skipReasons = mutableMapOf<String, Int>()
        val sentClientIds = mutableSetOf<UUID>()
        for (candidate in candidates) {
            val eval = eligibilityService.evaluate(candidate, sentClientIds)
            if (eval.result != EligibilityResult.ELIGIBLE) {
                skipReasons.merge(eval.result.name, 1, Int::plus)
                continue
            }
            val recommendation = recommendationService.recommend(candidate)
            val client = userRepository.findById(candidate.getClientId()).orElse(null) ?: continue
            val masterProfile = masterProfileRepository.findById(candidate.getMasterProfileId()).orElse(null) ?: continue
            try {
                dispatchService.dispatch(client, masterProfile, eval, recommendation, candidate)
                sentClientIds.add(candidate.getClientId())
                sent++
            } catch (e: Exception) {
                log.error("Manual rebook dispatch failed for client={} master={}: {}", candidate.getClientId(), master.id, e.message)
                skipReasons.merge("DISPATCH_FAILED", 1, Int::plus)
            }
        }

        val skipped = skipReasons.values.sum()
        auditService.log(
            "RETENTION_MANUAL_REMIND", masterUser.id, "MASTER_PROFILE", master.id.toString(),
            """{"sent":$sent,"skipped":$skipped}""",
        )
        meterRegistry.counter("retention.manual_remind").increment()
        meterRegistry.counter("retention.manual_sent").increment(sent.toDouble())
        return RemindResultDto(sent = sent, skipped = skipped, skipReasons = skipReasons)
    }

    private fun cutoffs(): Pair<Instant, Instant> {
        val now = Instant.now(clock)
        return now.minus(properties.preFilterDays.toLong(), ChronoUnit.DAYS) to
            now.minus(properties.cooldownDays.toLong(), ChronoUnit.DAYS)
    }
}
