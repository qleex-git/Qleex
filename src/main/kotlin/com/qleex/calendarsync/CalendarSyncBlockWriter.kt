package com.qleex.calendarsync

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.masters.enums.TimeBlockSource
import com.qleex.masters.repository.MasterTimeBlockRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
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

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun upsertBlock(profile: MasterProfile, interval: ExternalBusyInterval): BlockUpsertResult {
        val masterId = requireNotNull(profile.id) { "master profile lacks id" }
        val existing = timeBlockRepository.findByMasterIdAndExternalUid(masterId, interval.externalUid)
        return try {
            if (existing == null) {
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
                BlockUpsertResult.INSERTED
            } else if (existing.startsAt != interval.startsAt || existing.endsAt != interval.endsAt || existing.externalEtag != interval.etag) {
                // The entity's start/end are `val`; replace the row to apply the new range (a moved event).
                timeBlockRepository.delete(existing)
                timeBlockRepository.flush()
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
                BlockUpsertResult.UPDATED
            } else {
                BlockUpsertResult.UNCHANGED
            }
        } catch (e: DataIntegrityViolationException) {
            // Overlaps a manual block / another external event (GIST), or exceeds the 30d CHECK → skip.
            log.debug("Skipping external block {} for master {}: {}", interval.externalUid, masterId, e.message)
            BlockUpsertResult.SKIPPED_CONFLICT
        }
    }

    companion object {
        const val EXTERNAL_REASON = "Внешний календарь"
    }
}
