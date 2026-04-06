package com.qleex.common.lifecycle

import com.qleex.masters.MasterProfileLifecycleService
import com.qleex.salons.SalonLifecycleService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class ProfileDeletionFinalizer(
    private val masterProfileLifecycleService: MasterProfileLifecycleService,
    private val salonLifecycleService: SalonLifecycleService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 30 3 * * *")
    fun finalizeExpiredDeletions() {
        log.info("Starting profile deletion finalization")
        try {
            masterProfileLifecycleService.finalizeExpiredDeletions()
        } catch (e: Exception) {
            log.error("Error finalizing master profile deletions", e)
        }
        try {
            salonLifecycleService.finalizeExpiredDeletions()
        } catch (e: Exception) {
            log.error("Error finalizing salon deletions", e)
        }
        log.info("Profile deletion finalization complete")
    }
}
