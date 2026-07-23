package com.qleex.salons.repository

import com.qleex.salons.entity.SalonResource
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonResourceRepository : JpaRepository<SalonResource, UUID> {
    fun findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId: UUID): List<SalonResource>
    fun findAllBySalonIdOrderBySortOrder(salonId: UUID): List<SalonResource>
    fun countBySalonIdAndIsActiveTrue(salonId: UUID): Int

    /**
     * Total rows for the salon, incl. soft-deleted. Used to derive a fresh [SalonResource.sortOrder]:
     * because rows are only ever soft-deleted (never removed), the total count is monotonic, so a new
     * resource never collides with an existing active one — unlike the active-only count, which reuses
     * a freed slot after a deactivation.
     */
    fun countBySalonId(salonId: UUID): Int
}
