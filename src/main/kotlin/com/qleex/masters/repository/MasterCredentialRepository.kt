package com.qleex.masters.repository

import com.qleex.masters.entity.MasterCredential
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterCredentialRepository : JpaRepository<MasterCredential, UUID> {
    fun findAllByMasterIdOrderBySortOrderAsc(masterId: UUID): List<MasterCredential>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterCredential?
    fun countByMasterId(masterId: UUID): Long
    fun existsByMasterId(masterId: UUID): Boolean
}
