package com.qleex.auth.magiclink

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Retention sweep for `magic_link_tokens`. Runs **regardless of**
 * `app.auth.magic-link.enabled` so rows issued during a flag-ON window keep
 * getting purged after the flag flips OFF (152-ФЗ: email identifier is PII —
 * don't retain longer than necessary). [MagicLinkService.purgeStale] deletes by
 * created_at older than the rate-limit window, so the sweep never erodes the
 * rate-limit / cooldown window.
 */
@Component
class MagicLinkCleanupScheduler(
    private val magicLinkService: MagicLinkService,
    private val executor: ScheduledJobExecutor,
) {
    @Scheduled(fixedDelay = 600_000) // every 10 min
    fun purgeStaleMagicLinks() {
        executor.execute(
            JobConfig(
                name = "magic-link-cleanup",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            magicLinkService.purgeStale()
        }
    }
}
