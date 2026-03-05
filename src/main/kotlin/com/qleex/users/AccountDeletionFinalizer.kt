package com.qleex.users

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class AccountDeletionFinalizer(private val svc: AccountDeletionService) {
    private val log = LoggerFactory.getLogger(javaClass)

    // TODO: ShedLock при горизонтальном масштабировании
    @Scheduled(cron = "\${app.scheduling.deletion-finalize-cron:0 0 3 * * *}")
    fun run() {
        log.info("Account deletion finalization started")
        svc.finalizeExpiredDeletions()
        log.info("Account deletion finalization completed")
    }
}
