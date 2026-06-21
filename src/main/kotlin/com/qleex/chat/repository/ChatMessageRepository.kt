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

    /**
     * Visibility-filtered message list (M3). MASTER_ONLY rows are returned only when
     * :isMaster is true, CLIENT_ONLY only when false — so a client can never receive a
     * master-only system card, even across cursor pages. Filtering at the query layer (not
     * in-memory) keeps keyset pagination correct.
     */
    @Query(
        """SELECT m FROM ChatMessage m WHERE m.thread.id = :threadId
           AND (m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL
                OR (:isMaster = true AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.MASTER_ONLY)
                OR (:isMaster = false AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.CLIENT_ONLY))
           ORDER BY m.createdAt ASC, m.id ASC"""
    )
    fun findVisibleByThread(threadId: UUID, isMaster: Boolean, pageable: Pageable): List<ChatMessage>

    @Query(
        """SELECT m FROM ChatMessage m WHERE m.thread.id = :threadId
           AND (m.createdAt > :afterAt OR (m.createdAt = :afterAt AND m.id > :afterId))
           AND (m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL
                OR (:isMaster = true AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.MASTER_ONLY)
                OR (:isMaster = false AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.CLIENT_ONLY))
           ORDER BY m.createdAt ASC, m.id ASC"""
    )
    fun findVisibleAfterCursor(threadId: UUID, afterAt: Instant, afterId: UUID, isMaster: Boolean, pageable: Pageable): List<ChatMessage>

    /**
     * Latest message visible to the viewer — used by the inbox preview fallback for rows
     * whose denormalized last message is scoped away from this viewer.
     */
    @Query(
        """SELECT m FROM ChatMessage m WHERE m.thread.id = :threadId
           AND (m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL
                OR (:isMaster = true AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.MASTER_ONLY)
                OR (:isMaster = false AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.CLIENT_ONLY))
           ORDER BY m.createdAt DESC, m.id DESC"""
    )
    fun findLatestVisibleForViewer(threadId: UUID, isMaster: Boolean, pageable: Pageable): List<ChatMessage>

    /** Admin moderation read — fetch-joins sender to avoid N+1 across up to 500 messages. */
    @Query(
        """SELECT m FROM ChatMessage m JOIN FETCH m.sender
           WHERE m.thread.id = :threadId ORDER BY m.createdAt ASC, m.id ASC"""
    )
    fun findByThreadIdWithSender(threadId: UUID, pageable: Pageable): List<ChatMessage>

    fun findByThreadIdAndClientMessageId(threadId: UUID, clientMessageId: UUID): ChatMessage?

    // Unread excludes SYSTEM cards AND any non-ALL-visibility message: a scoped message must
    // never count as unread for a viewer who can't see it. (Today all scoped messages are SYSTEM,
    // so this is belt-and-suspenders, but it stays correct if a scoped non-SYSTEM type is added.)
    @Query(
        """SELECT COUNT(m) FROM ChatMessage m
           WHERE m.thread.id = :threadId AND m.sender.id != :userId AND m.createdAt > :lastReadAt
             AND m.messageType <> com.qleex.chat.enums.ChatMessageType.SYSTEM
             AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL"""
    )
    fun countUnreadAfterCursor(threadId: UUID, userId: UUID, lastReadAt: Instant): Int

    @Query(
        """SELECT COUNT(m) FROM ChatMessage m
           WHERE m.thread.id IN :threadIds AND m.sender.id != :userId AND m.createdAt > :lastReadAt
             AND m.messageType <> com.qleex.chat.enums.ChatMessageType.SYSTEM
             AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL"""
    )
    fun countUnreadAfterCursorBatch(threadIds: List<UUID>, userId: UUID, lastReadAt: Instant): Int

    fun countByThreadId(threadId: UUID): Int

    /**
     * Aggregate unread across every thread the user participates in — for the nav badge.
     * Excludes own + SYSTEM + non-ALL-visibility messages, and threads the user has ARCHIVED
     * (archived conversations shouldn't inflate the badge). Honors each thread's read cursor.
     */
    // Explicit LEFT JOINs (not `m.thread.booking.client.id` path-nav) so a relationship thread's
    // NULL booking does not force an implicit inner join that would drop its unread from the badge.
    @Query(
        """SELECT COUNT(m) FROM ChatMessage m
           JOIN m.thread t
           LEFT JOIN t.booking b
           LEFT JOIN b.client bc
           LEFT JOIN b.master mp
           LEFT JOIN mp.user mpu
           LEFT JOIN t.client tc
           LEFT JOIN t.masterUser tmu
           WHERE (bc.id = :userId OR mpu.id = :userId OR tc.id = :userId OR tmu.id = :userId)
             AND m.sender.id <> :userId
             AND m.messageType <> com.qleex.chat.enums.ChatMessageType.SYSTEM
             AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL
             AND NOT EXISTS (
                 SELECT 1 FROM ChatThreadPref p
                 WHERE p.threadId = t.id AND p.userId = :userId AND p.archivedAt IS NOT NULL)
             AND m.createdAt > COALESCE(
                 (SELECT c.lastReadAt FROM ChatReadCursor c WHERE c.threadId = t.id AND c.userId = :userId),
                 :epoch)""",
    )
    fun countUnreadTotalForUser(userId: UUID, epoch: Instant): Int

    /**
     * Per-thread unread counts for a batch of threads in ONE query (replaces an N+1 loop).
     * Each row is [threadId, count]. Honors each thread's read cursor via the correlated
     * COALESCE subquery; excludes own + SYSTEM + non-ALL-visibility messages.
     */
    @Query(
        """SELECT m.thread.id, COUNT(m) FROM ChatMessage m
           WHERE m.thread.id IN :threadIds AND m.sender.id <> :userId
             AND m.messageType <> com.qleex.chat.enums.ChatMessageType.SYSTEM
             AND m.visibility = com.qleex.chat.enums.ChatMessageVisibility.ALL
             AND m.createdAt > COALESCE(
                 (SELECT c.lastReadAt FROM ChatReadCursor c WHERE c.threadId = m.thread.id AND c.userId = :userId),
                 :epoch)
           GROUP BY m.thread.id""",
    )
    fun countUnreadPerThread(threadIds: List<UUID>, userId: UUID, epoch: Instant): List<Array<Any>>

    // Retention exclusions are NULL-safe by construction: the booking-keyed subquery's inner IN filters
    // out UNKNOWN rows (pair-chat tickets have booking_id NULL, so they never wrongly protect/expose a
    // thread), and the thread-keyed subquery's `st2.thread.id IS NOT NULL` guard ensures it never returns
    // a NULL into the NOT IN set (a NULL there would make NOT IN UNKNOWN and silently purge nothing).
    @Modifying
    @Query(
        """DELETE FROM ChatMessage m WHERE m.createdAt < :cutoff
           AND m.thread.id NOT IN (
               SELECT t.id FROM BookingChatThread t
               WHERE t.booking.id IN (SELECT st.booking.id FROM SupportTicket st WHERE st.status IN ('OPEN', 'IN_PROGRESS'))
           )
           AND m.thread.id NOT IN (
               SELECT st2.thread.id FROM SupportTicket st2
               WHERE st2.thread.id IS NOT NULL AND st2.status IN ('OPEN', 'IN_PROGRESS')
           )"""
    )
    fun deleteOlderThanExcludingReported(cutoff: Instant): Int

    /** Attachment object keys that the retention purge will remove — for S3 cleanup first. */
    @Query(
        """SELECT m.attachmentObjectKey FROM ChatMessage m
           WHERE m.createdAt < :cutoff AND m.attachmentObjectKey IS NOT NULL
           AND m.thread.id NOT IN (
               SELECT t.id FROM BookingChatThread t
               WHERE t.booking.id IN (SELECT st.booking.id FROM SupportTicket st WHERE st.status IN ('OPEN', 'IN_PROGRESS'))
           )
           AND m.thread.id NOT IN (
               SELECT st2.thread.id FROM SupportTicket st2
               WHERE st2.thread.id IS NOT NULL AND st2.status IN ('OPEN', 'IN_PROGRESS')
           )"""
    )
    fun findAttachmentKeysOlderThanExcludingReported(cutoff: Instant): List<String>
}
