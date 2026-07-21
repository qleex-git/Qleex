package com.qleex.masters.repository

import com.qleex.masters.entity.MasterService
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface MasterServiceRepository : JpaRepository<MasterService, UUID> {

    @Query("SELECT COALESCE(MAX(s.sortOrder), -1) FROM MasterService s WHERE s.master.id = :masterId")
    fun findMaxSortOrderByMasterId(@org.springframework.data.repository.query.Param("masterId") masterId: UUID): Int

    fun findAllByMasterId(masterId: UUID): List<MasterService>

    fun findAllByMasterIdAndIsActiveTrue(masterId: UUID): List<MasterService>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterService?
    fun countByMasterIdAndIsActiveTrue(masterId: UUID): Long
    fun findAllByMasterIdInAndIsActiveTrue(masterIds: List<UUID>): List<MasterService>
    fun existsByMasterIdAndIsActiveTrue(masterId: UUID): Boolean

    @Query(
        """
        SELECT s FROM MasterService s JOIN FETCH s.master m
        WHERE s.category IS NULL AND s.isActive = true AND m.isActive = true
        ORDER BY s.createdAt DESC
        """,
        countQuery = """
        SELECT COUNT(s) FROM MasterService s JOIN s.master m
        WHERE s.category IS NULL AND s.isActive = true AND m.isActive = true
        """,
    )
    fun findUncategorizedActive(pageable: Pageable): Page<MasterService>

    @Query("SELECT COUNT(s) FROM MasterService s JOIN s.master m WHERE s.category IS NULL AND s.isActive = true AND m.isActive = true")
    fun countUncategorizedActive(): Long

    /**
     * Declared rebooking cadence in DAYS, or null when the master never set one
     * (or the service no longer exists). Scalar projection on purpose — the retention
     * scheduler asks this per candidate and has no use for the rest of the row.
     */
    @Query("SELECT s.rebookIntervalDays FROM MasterService s WHERE s.id = :id")
    fun findRebookIntervalDaysById(@org.springframework.data.repository.query.Param("id") id: UUID): Int?
}
