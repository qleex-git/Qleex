package com.qleex.bot

import com.qleex.clientnotes.BirthdayDateResolver
import com.qleex.clientnotes.ClientNoteRepository
import com.qleex.common.outbox.BirthdayGreetingEventData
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
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

@Component
class BirthdayScheduler(
    private val masterProfileRepository: MasterProfileRepository,
    private val clientNoteRepository: ClientNoteRepository,
    private val outboxService: OutboxService,
    private val executor: ScheduledJobExecutor,
    private val suppressionRepository: NotificationCategoryOptOutRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.scheduler.birthday-delay:3600000}")
    fun sendBirthdayGreetings() {
        executor.execute(
            JobConfig(
                name = "birthday-greeting",
                lockLease = Duration.ofMinutes(50),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 100, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            processAllMasters()
        }
    }

    @Transactional
    fun processAllMasters() {
        val now = Instant.now(clock)
        var sent = 0
        var page = 0
        val pageSize = 100

        while (true) {
            val batch = masterProfileRepository.findAllByIsActiveTrue(PageRequest.of(page, pageSize))
            if (batch.isEmpty) break

            for (master in batch) {
                sent += processMaster(master, now)
            }
            if (!batch.hasNext()) break
            page++
        }

        if (sent > 0) log.info("birthday: sent {} greeting events", sent)
    }

    private fun processMaster(master: com.qleex.masters.entity.MasterProfile, now: Instant): Int {
        val zone = try { ZoneId.of(master.timezone) } catch (_: Exception) { return 0 }
        val localNow = now.atZone(zone)
        val localTime = localNow.toLocalTime()

        // Send window: 09:00 -- 09:29
        if (localTime.hour != 9 || localTime.minute > 29) return 0

        val today = localNow.toLocalDate()
        val year = today.year
        var sent = 0

        val eligible = clientNoteRepository.findEligibleForGreeting(master.id!!, year)
        for (cn in eligible) {
            val birthday = cn.birthday ?: continue
            if (!BirthdayDateResolver.matchesToday(birthday, today)) continue

            // Check suppression
            if (suppressionRepository.existsByUserIdAndCategory(cn.client.id!!, SuppressionCategory.BIRTHDAY_MESSAGES)) {
                cn.lastBirthdayGreetingYear = year // mark to avoid re-check
                continue
            }

            val data = BirthdayGreetingEventData(
                masterId = master.user.id!!,
                masterChatId = master.user.telegramMasterChatId,
                masterName = master.displayName,
                clientId = cn.client.id!!,
                clientChatId = cn.client.telegramClientChatId,
                clientName = cn.client.name,
                masterTimezone = master.timezone,
                date = today,
            )

            outboxService.publish(DomainEvent.BirthdayGreeting(master.id!!, data))
            cn.lastBirthdayGreetingYear = year
            sent++
        }
        return sent
    }
}
