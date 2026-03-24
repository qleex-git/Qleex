package com.qleex.packages

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Component
class PackageExpiryScheduler(
    private val clientPackageRepository: ClientPackageRepository,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 4 * * *")
    fun expirePackages() {
        executor.execute(
            JobConfig(
                name = "package-expiry",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val expired = clientPackageRepository.findExpired(ClientPackageStatus.ACTIVE, Instant.now(clock))
            expired.forEach { it.status = ClientPackageStatus.EXPIRED }
            clientPackageRepository.saveAll(expired)
            if (expired.isNotEmpty()) log.info("package_expiry: expired {} packages", expired.size)
        }
    }
}
