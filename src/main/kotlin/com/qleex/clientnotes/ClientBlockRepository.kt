package com.qleex.clientnotes

import com.qleex.clientnotes.entity.ClientBlock
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ClientBlockRepository : JpaRepository<ClientBlock, UUID> {
    fun existsByMasterIdAndClientId(masterId: UUID, clientId: UUID): Boolean
    fun findByMasterIdAndClientId(masterId: UUID, clientId: UUID): ClientBlock?
    fun findAllByMasterIdOrderByCreatedAtDesc(masterId: UUID): List<ClientBlock>
    fun deleteByMasterIdAndClientId(masterId: UUID, clientId: UUID): Long
}
