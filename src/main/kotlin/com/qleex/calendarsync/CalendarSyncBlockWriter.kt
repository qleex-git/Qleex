package com.qleex.calendarsync

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.masters.enums.TimeBlockSource
import com.qleex.masters.repository.MasterTimeBlockRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

/** Outcome of upserting one external interval into master_time_blocks. */
enum class BlockUpsertResult { INSERTED, UPDATED, UNCHANGED, SKIPPED_CONFLICT }

/**
 * T2.2 — writes pulled external intervals into `master_time_blocks(source=EXTERNAL_SYNC)`. Each upsert
 * runs in its OWN transaction (REQUIRES_NEW) so a single GIST-overlap / CHECK violation (an external
 * event clashing with a manual block, or two external events overlapping) rolls back only that one
 * block and the pull continues — a normal @Transactional would mark the whole tx rollback-only on the
 * first violation. Called from [CalendarPullService] (a different bean) so the proxy actually applies.
 */
@Service
class CalendarSyncBlockWriter(
    private val timeBlockRepository: MasterTimeBlockRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Bulk-remove synced blocks whose external events vanished upstream. Never touches MANUAL blocks. */
    @Transactional
    fun deleteBlocks(blockIds: Collection<UUID>) {
        if (blockIds.isNotEmpty()) timeBlockRepository.deleteAllById(blockIds)
    }

    /**
     * Each block in its OWN tx (REQUIRES_NEW) so one block's failure can't roll back the others.
     *
     * We PRE-CHECK the 30-day CHECK and the GIST overlap rather than relying on catch-the-violation:
     * a constraint violation marks the REQUIRES_NEW tx rollback-only, and catching it + returning would
     * surface as an UnexpectedRollbackException at the call boundary (defeating the per-block isolation).
     * Pre-checking keeps the common path clean; a rare concurrent insert that still races the GIST throws
     * out of here and is absorbed by the pull loop's per-block guard.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun upsertBlock(profile: MasterProfile, interval: ExternalBusyInterval): BlockUpsertResult {
        val masterId = requireNotNull(profile.id) { "master profile lacks id" }
        if (!interval.endsAt.isAfter(interval.startsAt)) return BlockUpsertResult.SKIPPED_CONFLICT
        if (Duration.between(interval.startsAt, interval.endsAt) > MAX_BLOCK_DURATION) {
            // Exceeds the master_time_blocks duration CHECK — can't represent; skip (logged).
            log.debug("Skipping external block {} for master {}: exceeds max duration", interval.externalUid, masterId)
            return BlockUpsertResult.SKIPPED_CONFLICT
        }

        val existing = timeBlockRepository.findByMasterIdAndExternalUid(masterId, interval.externalUid)
        if (existing != null &&
            existing.startsAt == interval.startsAt && existing.endsAt == interval.endsAt &&
            existing.externalEtag == interval.etag
        ) {
            return BlockUpsertResult.UNCHANGED
        }

        // Does the (new) range collide with any OTHER block (manual or another synced event)?
        val overlaps = if (existing?.id != null) {
            timeBlockRepository.existsOverlappingExcluding(masterId, interval.startsAt, interval.endsAt, existing.id!!)
        } else {
            timeBlockRepository.existsOverlapping(masterId, interval.startsAt, interval.endsAt)
        }
        if (overlaps) return BlockUpsertResult.SKIPPED_CONFLICT

        if (existing != null) {
            timeBlockRepository.delete(existing) // moved event: replace the row (start/end are immutable val)
            timeBlockRepository.flush()
        }
        timeBlockRepository.save(
            MasterTimeBlock(
                master = profile,
                startsAt = interval.startsAt,
                endsAt = interval.endsAt,
                reason = EXTERNAL_REASON,
                source = TimeBlockSource.EXTERNAL_SYNC,
                externalUid = interval.externalUid,
                externalEtag = interval.etag,
            ),
        )
        return if (existing == null) BlockUpsertResult.INSERTED else BlockUpsertResult.UPDATED
    }

    companion object {
        const val EXTERNAL_REASON = "Внешний календарь"
        // Mirrors the master_time_blocks chk_time_block_max_duration (30 days) — pre-checked here.
        private val MAX_BLOCK_DURATION: Duration = Duration.ofDays(30)
    }
}
