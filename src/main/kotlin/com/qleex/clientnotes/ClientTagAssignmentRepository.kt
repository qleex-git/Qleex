package com.qleex.clientnotes

import com.qleex.clientnotes.entity.ClientTagAssignment
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ClientTagAssignmentRepository : JpaRepository<ClientTagAssignment, UUID> {
    fun findAllByMasterIdAndClientId(masterId: UUID, clientId: UUID): List<ClientTagAssignment>
    fun findAllByMasterIdAndClientIdIn(masterId: UUID, clientIds: Collection<UUID>): List<ClientTagAssignment>
    fun deleteByMasterIdAndClientIdAndTagId(masterId: UUID, clientId: UUID, tagId: UUID): Long
    fun countByMasterIdAndClientId(masterId: UUID, clientId: UUID): Long
}
