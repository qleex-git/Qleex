package com.qleex.chat.repository

import com.qleex.chat.entity.BookingChatThread
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface BookingChatThreadRepository : JpaRepository<BookingChatThread, UUID> {
    fun findByBookingId(bookingId: UUID): BookingChatThread?
    fun findAllByBookingIdIn(bookingIds: List<UUID>): List<BookingChatThread>

    /** The pair-chat (relationship) thread for a (master, client) — bookingless. */
    fun findByMasterUserIdAndClientIdAndBookingIsNull(masterUserId: UUID, clientId: UUID): BookingChatThread?

    /**
     * Inbox query: every thread the user participates in, as a booking participant (client OR
     * master) OR a relationship participant (client OR masterUser), newest activity first. LEFT JOIN
     * FETCH so bookingless relationship threads are NOT dropped; all joins are to-one so this composes
     * with Pageable. Threads with no message yet sort last.
     */
    @Query(
        """SELECT t FROM BookingChatThread t
           LEFT JOIN FETCH t.booking b
           LEFT JOIN FETCH b.client
           LEFT JOIN FETCH b.master mp
           LEFT JOIN FETCH mp.user
           LEFT JOIN FETCH b.service
           LEFT JOIN FETCH t.masterUser tmu
           LEFT JOIN FETCH t.client tc
           WHERE (b IS NOT NULL AND (b.client.id = :userId OR mp.user.id = :userId))
              OR tc.id = :userId OR tmu.id = :userId
           ORDER BY t.lastMessageAt DESC NULLS LAST, t.openedAt DESC""",
    )
    fun findThreadsForUser(userId: UUID, pageable: Pageable): List<BookingChatThread>

    /**
     * C2 (rebook auto-card): the most recent thread for a (client, master-profile) pair. The
     * rebook reminder carries no bookingId — it targets the relationship — so we post the nudge
     * into the thread of their last shared booking. Ordered by the booking start; caller takes
     * the first via PageRequest.of(0, 1). Empty when the pair never had a chat thread.
     */
    @Query(
        """SELECT t FROM BookingChatThread t
           WHERE t.booking.client.id = :clientId AND t.booking.master.id = :masterProfileId
           ORDER BY t.booking.startsAt DESC""",
    )
    fun findLatestForRelationship(clientId: UUID, masterProfileId: UUID, pageable: Pageable): List<BookingChatThread>

    /**
     * Self-heal the denormalized last-message cache: recompute from the chronologically-latest
     * message per thread and update only the rows that have drifted. Returns the number of rows
     * corrected — exposed as a drift metric. Threads with no messages are left as NULL (correct).
     */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            UPDATE booking_chat_threads t
            SET last_message_at = m.created_at,
                last_message_preview = left(m.message, 100),
                last_message_sender_id = m.sender_id,
                last_message_visibility = m.visibility
            FROM (
                SELECT DISTINCT ON (thread_id) thread_id, created_at, message, sender_id, visibility
                FROM chat_messages
                ORDER BY thread_id, created_at DESC, id DESC
            ) m
            WHERE m.thread_id = t.id
              AND (t.last_message_at IS DISTINCT FROM m.created_at
                   OR t.last_message_sender_id IS DISTINCT FROM m.sender_id
                   OR t.last_message_preview IS DISTINCT FROM left(m.message, 100)
                   OR t.last_message_visibility IS DISTINCT FROM m.visibility)
        """,
    )
    fun reconcileLastMessage(): Int
}
