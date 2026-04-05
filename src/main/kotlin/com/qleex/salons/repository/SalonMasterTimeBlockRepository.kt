package com.qleex.salons.repository

import com.qleex.salons.entity.SalonMasterTimeBlock
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface SalonMasterTimeBlockRepository : JpaRepository<SalonMasterTimeBlock, UUID> {

    @Query(
        """SELECT t FROM SalonMasterTimeBlock t
           WHERE t.salonMaster.id = :smId AND t.startsAt < :rangeEnd AND t.endsAt > :rangeStart
           ORDER BY t.startsAt""",
    )
    fun findOverlappingRange(
        @Param("smId") salonMasterId: UUID,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
    ): List<SalonMasterTimeBlock>

    fun findByIdAndSalonMasterId(id: UUID, salonMasterId: UUID): SalonMasterTimeBlock?

    @Query(
        """SELECT COUNT(t) > 0 FROM SalonMasterTimeBlock t
           WHERE t.salonMaster.id = :smId AND t.startsAt < :endsAt AND t.endsAt > :startsAt""",
    )
    fun existsOverlapping(
        @Param("smId") salonMasterId: UUID,
        @Param("startsAt") startsAt: Instant,
        @Param("endsAt") endsAt: Instant,
    ): Boolean
}
