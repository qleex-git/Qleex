package com.qleex.users

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class AccountDeletionFinalizer(private val svc: AccountDeletionService) {
    private val log = LoggerFactory.getLogger(javaClass)

    // TODO(ops, 2026-06-01): migrate to ScheduledJobExecutor when scaling horizontally
    // Risk: concurrent runs on multiple instances may duplicate deletion processing.
    // Mitigation: finalizeExpiredDeletions() is idempotent (status check before acting),
    // but wastes resources and logs noise. Add ShedLock before scaling to 2+ instances.
    @Scheduled(cron = "\${app.scheduling.deletion-finalize-cron:0 0 3 * * *}")
    fun run() {
        log.info("Account deletion finalization started")
        svc.finalizeExpiredDeletions()
        log.info("Account deletion finalization completed")
    }
}
