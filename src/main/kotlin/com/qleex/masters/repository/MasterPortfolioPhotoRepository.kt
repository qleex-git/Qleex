package com.qleex.masters.repository

import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.enums.ModerationStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface MasterPortfolioPhotoRepository : JpaRepository<MasterPortfolioPhoto, UUID> {
    fun findAllByMasterIdOrderBySortOrderAsc(masterId: UUID): List<MasterPortfolioPhoto>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterPortfolioPhoto?
    fun countByMasterId(masterId: UUID): Long
    fun existsByMasterId(masterId: UUID): Boolean

    /**
     * Count photos awaiting admin review. Used by
     * [com.qleex.admin.ModerationDigestScheduler] to populate the daily
     * moderation digest. Was previously a `0L` stub because the
     * [ModerationStatus] enum didn't have a PENDING value (added 2026-05-24
     * via V63 migration).
     */
    fun countByModerationStatus(status: ModerationStatus): Long

    fun findAllByMasterIdAndServiceIdOrderBySortOrderAsc(masterId: UUID, serviceId: UUID): List<MasterPortfolioPhoto>

    @Modifying
    @Query("UPDATE MasterPortfolioPhoto p SET p.service = null WHERE p.service.id = :serviceId")
    fun unlinkByServiceId(@Param("serviceId") serviceId: UUID): Int

    @Query(
        value = "SELECT p FROM MasterPortfolioPhoto p JOIN FETCH p.master ORDER BY p.createdAt DESC, p.id DESC",
        countQuery = "SELECT COUNT(p) FROM MasterPortfolioPhoto p",
    )
    fun findAllWithMaster(pageable: Pageable): Page<MasterPortfolioPhoto>

    @Query(
        value = "SELECT p FROM MasterPortfolioPhoto p JOIN FETCH p.master WHERE p.moderationStatus = :status ORDER BY p.createdAt DESC, p.id DESC",
        countQuery = "SELECT COUNT(p) FROM MasterPortfolioPhoto p WHERE p.moderationStatus = :status",
    )
    fun findAllWithMasterByModerationStatus(@Param("status") status: ModerationStatus, pageable: Pageable): Page<MasterPortfolioPhoto>
}
