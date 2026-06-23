package com.qleex.masters.repository

import com.qleex.masters.entity.MasterRecurringBreak
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterRecurringBreakRepository : JpaRepository<MasterRecurringBreak, UUID> {

    fun findAllByMasterId(masterId: UUID): List<MasterRecurringBreak>

    // Batch slot/next-slot services resolve many masters at once — load all their rules in one query
    // to avoid an N+1 over the catalog.
    fun findAllByMasterIdIn(masterIds: Collection<UUID>): List<MasterRecurringBreak>

    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterRecurringBreak?
}
