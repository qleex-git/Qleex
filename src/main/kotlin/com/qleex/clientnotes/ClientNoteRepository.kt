package com.qleex.clientnotes

import com.qleex.clientnotes.entity.ClientNote
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ClientNoteRepository : JpaRepository<ClientNote, UUID> {
    fun findByMasterIdAndClientId(masterId: UUID, clientId: UUID): ClientNote?
    fun findAllByMasterIdOrderByUpdatedAtDesc(masterId: UUID): List<ClientNote>
    fun findAllByMasterIdAndClientIdIn(masterId: UUID, clientIds: Collection<UUID>): List<ClientNote>
    fun deleteByMasterIdAndClientId(masterId: UUID, clientId: UUID): Long
}
