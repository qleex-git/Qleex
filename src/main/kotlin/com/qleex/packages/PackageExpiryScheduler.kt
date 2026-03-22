package com.qleex.packages

import com.qleex.common.lock.SchedulerLockService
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
    private val lockService: SchedulerLockService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 4 * * *")
    fun expirePackages() {
        lockService.withLock("package-expiry", Duration.ofMinutes(10)) {
            val expired = clientPackageRepository.findExpired(ClientPackageStatus.ACTIVE, Instant.now(clock))
            expired.forEach { it.status = ClientPackageStatus.EXPIRED }
            clientPackageRepository.saveAll(expired)
            if (expired.isNotEmpty()) log.info("package_expiry: expired {} packages", expired.size)
        }
    }
}
