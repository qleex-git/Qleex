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

    @org.springframework.data.jpa.repository.Query(
        "SELECT COUNT(m) FROM TeamChatMessage m WHERE m.thread.id = :threadId AND m.createdAt > :after",
    )
    fun countByThreadIdAfter(
        @org.springframework.data.repository.query.Param("threadId") threadId: UUID,
        @org.springframework.data.repository.query.Param("after") after: java.time.Instant,
    ): Long
}

interface TeamChatReadRepository : JpaRepository<TeamChatRead, UUID> {
    fun findByUserIdAndThreadId(userId: UUID, threadId: UUID): TeamChatRead?
}
