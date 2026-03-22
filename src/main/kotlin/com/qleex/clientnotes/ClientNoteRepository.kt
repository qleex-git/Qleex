package com.qleex.clientnotes

import com.qleex.clientnotes.entity.ClientNote
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface ClientNoteRepository : JpaRepository<ClientNote, UUID> {
    fun findByMasterIdAndClientId(masterId: UUID, clientId: UUID): ClientNote?
    fun findAllByMasterIdOrderByUpdatedAtDesc(masterId: UUID): List<ClientNote>
    fun findAllByMasterIdAndClientIdIn(masterId: UUID, clientIds: Collection<UUID>): List<ClientNote>
    fun deleteByMasterIdAndClientId(masterId: UUID, clientId: UUID): Long

    @Query(
        "SELECT cn FROM ClientNote cn WHERE cn.master.id = :masterId AND cn.birthday IS NOT NULL AND (cn.lastBirthdayGreetingYear IS NULL OR cn.lastBirthdayGreetingYear < :year)",
    )
    fun findEligibleForGreeting(@Param("masterId") masterId: UUID, @Param("year") year: Int): List<ClientNote>
}
