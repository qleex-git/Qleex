package com.qleex.salons.teamchat

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface TeamChatThreadRepository : JpaRepository<TeamChatThread, UUID> {
    fun findBySalonId(salonId: UUID): TeamChatThread?
}

interface TeamChatMessageRepository : JpaRepository<TeamChatMessage, UUID> {
    fun findAllByThreadIdOrderByCreatedAtDesc(threadId: UUID, pageable: Pageable): List<TeamChatMessage>
    fun countByThreadId(threadId: UUID): Long
}
