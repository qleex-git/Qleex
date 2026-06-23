package com.qleex.calendarsync

import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import com.qleex.calendarsync.repository.CalendarSyncAccountRepository
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * T2.2 — periodic CalDAV PULL: refreshes every connected pull-capable calendar's busy blocks. Mirrors
 * [com.qleex.retention.RebookReminderScheduler] (flag-gated early-return, ScheduledJobExecutor for the
 * lease-lock + metrics). Per-account work is itself locked + resilient (CalendarPullService), so a
 * single bad account never aborts the batch. ERROR accounts are retried (transient failures self-heal);
 * DISABLED ones are skipped.
 */
@Component
class CalendarSyncScheduler(
    private val accountRepository: CalendarSyncAccountRepository,
    private val pullService: CalendarPullService,
    private val properties: CalendarSyncProperties,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 */15 * * * *", zone = "Europe/Moscow")
    fun run() {
        if (!properties.enabled) return
        executor.execute(
            JobConfig(
                name = "calendar-sync-pull",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.GENERAL,
                batchSize = 100, // declarative
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative
            ),
        ) {
            val accounts = accountRepository.findAllByStatusInAndDirectionIn(
                listOf(SyncAccountStatus.ACTIVE, SyncAccountStatus.ERROR),
                listOf(SyncDirection.PULL, SyncDirection.BOTH),
            )
            for (account in accounts) {
                runCatching { pullService.syncAccount(account) }
                    .onFailure { log.warn("Scheduled calendar pull failed for account {}: {}", account.id, it.message) }
            }
        }
    }
}
