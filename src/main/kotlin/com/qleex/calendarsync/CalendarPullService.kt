package com.qleex.calendarsync

import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import com.qleex.calendarsync.repository.CalendarSyncAccountRepository
import com.qleex.common.lock.SchedulerLockService
import com.qleex.masters.enums.TimeBlockSource
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Per-account pull result (for the scheduler/controller to report + metrics). */
data class PullOutcome(
    val status: SyncAccountStatus,
    val inserted: Int = 0,
    val updated: Int = 0,
    val deleted: Int = 0,
    val skipped: Int = 0,
    val error: String? = null,
)

/**
 * T2.2 — PULL: read an external calendar's busy events and reflect them as
 * `master_time_blocks(EXTERNAL_SYNC)`, so the master's Qleex availability respects their other calendar.
 * Reconciles (insert new / move changed / delete vanished) and NEVER touches MANUAL blocks. Per-account
 * locked so a manual + scheduled pull can't race. Resilient: one bad event is skipped (see
 * [CalendarSyncBlockWriter]), and a whole-account failure flips the account to ERROR without throwing.
 */
@Service
class CalendarPullService(
    private val accountRepository: CalendarSyncAccountRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val blockWriter: CalendarSyncBlockWriter,
    private val ports: List<CalendarSyncPort>,
    private val properties: CalendarSyncProperties,
    private val lockService: SchedulerLockService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun syncAccount(account: CalendarSyncAccount): PullOutcome {
        if (!properties.enabled) return PullOutcome(SyncAccountStatus.DISABLED)
        if (account.direction == SyncDirection.PUSH) return PullOutcome(account.status) // push-only: nothing to pull
        if (account.status == SyncAccountStatus.DISABLED) return PullOutcome(SyncAccountStatus.DISABLED)

        val port = ports.firstOrNull { it.supports(account.provider) }
            ?: return fail(account, "no port supports ${account.provider}")
        val masterId = account.masterId
        val profile = masterProfileRepository.findById(masterId).orElse(null)
            ?: return fail(account, "master profile $masterId not found")
        val zone = runCatching { ZoneId.of(profile.timezone) }.getOrDefault(ZoneId.of("UTC"))

        val now = Instant.now(clock)
        val to = now.plus(Duration.ofDays(properties.pullWindowDays.toLong()))

        val outcome = lockService.withLock("calsync:pull:${account.id}", Duration.ofMinutes(5)) {
            try {
                val pulled = port.pullBusy(account, now, to, zone)
                val pulledUids = pulled.map { it.externalUid }.toSet()

                // Delete synced blocks whose upstream event vanished — but only ones in our pull window
                // (don't delete a far-future synced block just because this window didn't include it).
                val existing = timeBlockRepository.findAllByMasterIdAndSource(masterId, TimeBlockSource.EXTERNAL_SYNC)
                val toDelete = existing
                    .filter { it.startsAt < to && it.endsAt > now } // overlaps the window we just refreshed
                    .filter { it.externalUid !in pulledUids }
                    .mapNotNull { it.id }
                blockWriter.deleteBlocks(toDelete)

                var inserted = 0; var updated = 0; var skipped = 0
                for (interval in pulled) {
                    when (blockWriter.upsertBlock(profile, interval)) {
                        BlockUpsertResult.INSERTED -> inserted++
                        BlockUpsertResult.UPDATED -> updated++
                        BlockUpsertResult.SKIPPED_CONFLICT -> skipped++
                        BlockUpsertResult.UNCHANGED -> {}
                    }
                }

                account.status = SyncAccountStatus.ACTIVE
                account.lastSyncedAt = now
                account.lastError = null
                account.updatedAt = now
                accountRepository.save(account)

                meterRegistry.counter("calendarsync.pull", "result", "ok").increment()
                log.info("CalDAV pull {} master {}: +{} ~{} -{} (skipped {})", account.id, masterId, inserted, updated, toDelete.size, skipped)
                PullOutcome(SyncAccountStatus.ACTIVE, inserted, updated, toDelete.size, skipped)
            } catch (e: Exception) {
                markError(account, e.message, now)
                meterRegistry.counter("calendarsync.pull", "result", "error").increment()
                log.warn("CalDAV pull failed for account {}: {}", account.id, e.message)
                PullOutcome(SyncAccountStatus.ERROR, error = e.message)
            }
        }
        // Lock not acquired (a concurrent pull holds it) → report current status, nothing changed.
        return outcome ?: PullOutcome(account.status)
    }

    private fun fail(account: CalendarSyncAccount, reason: String): PullOutcome {
        markError(account, reason, Instant.now(clock))
        return PullOutcome(SyncAccountStatus.ERROR, error = reason)
    }

    private fun markError(account: CalendarSyncAccount, message: String?, now: Instant) {
        account.status = SyncAccountStatus.ERROR
        account.lastError = message?.take(500)
        account.updatedAt = now
        accountRepository.save(account)
    }
}
