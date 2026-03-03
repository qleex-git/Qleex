package com.qleex.masters.repository

import com.qleex.masters.entity.MasterPortfolioPhoto
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterPortfolioPhotoRepository : JpaRepository<MasterPortfolioPhoto, UUID> {
    fun findAllByMasterIdOrderBySortOrderAsc(masterId: UUID): List<MasterPortfolioPhoto>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterPortfolioPhoto?
    fun countByMasterId(masterId: UUID): Long
}
