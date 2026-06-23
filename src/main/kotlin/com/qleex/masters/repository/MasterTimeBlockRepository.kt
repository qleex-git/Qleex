package com.qleex.masters.repository

import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.masters.enums.TimeBlockSource
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface MasterTimeBlockRepository : JpaRepository<MasterTimeBlock, UUID> {

    @Query("SELECT t FROM MasterTimeBlock t WHERE t.master.id = :masterId AND t.startsAt < :rangeEnd AND t.endsAt > :rangeStart ORDER BY t.startsAt")
    fun findOverlappingRange(
        @Param("masterId") masterId: UUID,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
    ): List<MasterTimeBlock>

    @Query("SELECT t FROM MasterTimeBlock t WHERE t.master.id IN :masterIds AND t.startsAt < :rangeEnd AND t.endsAt > :rangeStart ORDER BY t.startsAt")
    fun findOverlappingRange(
        @Param("masterIds") masterIds: List<UUID>,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
    ): List<MasterTimeBlock>

    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterTimeBlock?

    @Query("SELECT COUNT(t) FROM MasterTimeBlock t WHERE t.master.id = :masterId AND t.endsAt > :now")
    fun countFutureByMasterId(@Param("masterId") masterId: UUID, @Param("now") now: Instant): Long

    @Query("SELECT COUNT(t) > 0 FROM MasterTimeBlock t WHERE t.master.id = :masterId AND t.startsAt < :endsAt AND t.endsAt > :startsAt")
    fun existsOverlapping(
        @Param("masterId") masterId: UUID,
        @Param("startsAt") startsAt: Instant,
        @Param("endsAt") endsAt: Instant,
    ): Boolean

    // T2.2 — overlap check that ignores one block (the row being moved during a pull upsert), so a
    // small shift of an external event isn't mistaken for a self-collision.
    @Query("SELECT COUNT(t) > 0 FROM MasterTimeBlock t WHERE t.master.id = :masterId AND t.id <> :excludeId AND t.startsAt < :endsAt AND t.endsAt > :startsAt")
    fun existsOverlappingExcluding(
        @Param("masterId") masterId: UUID,
        @Param("startsAt") startsAt: Instant,
        @Param("endsAt") endsAt: Instant,
        @Param("excludeId") excludeId: UUID,
    ): Boolean

    // T2.2 — idempotent CalDAV pull: look up the existing synced block for an external event UID.
    fun findByMasterIdAndExternalUid(masterId: UUID, externalUid: String): MasterTimeBlock?

    // T2.2 — all of a master's externally-synced blocks (reconcile: delete the ones no longer present
    // upstream). Only EXTERNAL_SYNC rows — the pull must NEVER touch a MANUAL block.
    fun findAllByMasterIdAndSource(masterId: UUID, source: TimeBlockSource): List<MasterTimeBlock>
}
