package com.qleex.masters.repository

import com.qleex.masters.entity.MasterService
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterServiceRepository : JpaRepository<MasterService, UUID> {
    fun findAllByMasterIdAndIsActiveTrue(masterId: UUID): List<MasterService>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterService?
    fun countByMasterIdAndIsActiveTrue(masterId: UUID): Long
    fun findAllByMasterIdInAndIsActiveTrue(masterIds: List<UUID>): List<MasterService>
    fun existsByMasterIdAndIsActiveTrue(masterId: UUID): Boolean
}
