package com.qleex.chat.repository

import com.qleex.chat.entity.ChatMessage
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface ChatMessageRepository : JpaRepository<ChatMessage, UUID> {

    @Query(
        """SELECT m FROM ChatMessage m WHERE m.thread.id = :threadId
           AND (m.createdAt > :afterAt OR (m.createdAt = :afterAt AND m.id > :afterId))
           ORDER BY m.createdAt ASC, m.id ASC"""
    )
    fun findAfterCursor(threadId: UUID, afterAt: Instant, afterId: UUID, pageable: Pageable): List<ChatMessage>

    fun findByThreadIdOrderByCreatedAtAscIdAsc(threadId: UUID, pageable: Pageable): List<ChatMessage>

    /** Admin moderation read — fetch-joins sender to avoid N+1 across up to 500 messages. */
    @Query(
        """SELECT m FROM ChatMessage m JOIN FETCH m.sender
           WHERE m.thread.id = :threadId ORDER BY m.createdAt ASC, m.id ASC"""
    )
    fun findByThreadIdWithSender(threadId: UUID, pageable: Pageable): List<ChatMessage>

    fun findByThreadIdAndClientMessageId(threadId: UUID, clientMessageId: UUID): ChatMessage?

    @Query(
        """SELECT COUNT(m) FROM ChatMessage m
           WHERE m.thread.id = :threadId AND m.sender.id != :userId AND m.createdAt > :lastReadAt"""
    )
    fun countUnreadAfterCursor(threadId: UUID, userId: UUID, lastReadAt: Instant): Int

    @Query(
        """SELECT COUNT(m) FROM ChatMessage m
           WHERE m.thread.id IN :threadIds AND m.sender.id != :userId AND m.createdAt > :lastReadAt"""
    )
    fun countUnreadAfterCursorBatch(threadIds: List<UUID>, userId: UUID, lastReadAt: Instant): Int

    fun countByThreadId(threadId: UUID): Int

    @Modifying
    @Query(
        """DELETE FROM ChatMessage m WHERE m.createdAt < :cutoff
           AND m.thread.id NOT IN (
               SELECT t.id FROM BookingChatThread t
               WHERE t.booking.id IN (SELECT st.booking.id FROM SupportTicket st WHERE st.status IN ('OPEN', 'IN_PROGRESS'))
           )"""
    )
    fun deleteOlderThanExcludingReported(cutoff: Instant): Int
}
