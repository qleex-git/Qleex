package com.qleex.clientnotes

import com.qleex.clientnotes.entity.MasterTag
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterTagRepository : JpaRepository<MasterTag, UUID> {
    fun findAllByMasterIdOrderBySortOrder(masterId: UUID): List<MasterTag>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterTag?
    fun countByMasterId(masterId: UUID): Long
    fun existsByMasterIdAndName(masterId: UUID, name: String): Boolean
}
