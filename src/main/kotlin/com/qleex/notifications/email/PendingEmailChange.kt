package com.qleex.notifications.email

import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * In-flight email-change record. Created at change-confirm time; lives in three
 * mutually-exclusive terminal states (XOR enforced by V49 check constraint):
 *  - [finalizedAt] — the 24-hour revert window expired without action; identity
 *    is now permanently the new email.
 *  - [revertedAt] — the user (typically owner of the OLD inbox) clicked the
 *    revert link in time; identity rolled back.
 *  - [revokedAt] — support staff force-revoked the change. Distinct from
 *    user-revert for forensic separation.
 *
 * Active rows are those with all three terminal columns null. Two partial
 * unique indexes guard concurrency:
 *  - one active revert token at a time per HMAC value (single-use atomic UPDATE
 *    in [PendingEmailChangeRepository.consumeRevertAtomic])
 *  - one active row per [newEmail] (prevents two users targeting the same
 *    address concurrently — the second insert hits the index and fails)
 *
 * See `docs/plans/email-system.md` §1.6 for the full revert-window model and
 * the rationale for anchoring [revertExpiresAt] to [oldEmailAlertSentAt] rather
 * than `createdAt` (defeats delay-attacks that would extend the victim's
 * effective window).
 */
@Entity
@Table(name = "pending_email_changes")
class PendingEmailChange(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "old_email", nullable = false)
    val oldEmail: String,

    @Column(name = "new_email", nullable = false)
    val newEmail: String,

    @Column(name = "revert_token_hash", nullable = false)
    val revertTokenHash: String,

    @Column(name = "old_email_alert_sent_at", nullable = false)
    val oldEmailAlertSentAt: Instant,

    @Column(name = "revert_expires_at", nullable = false)
    val revertExpiresAt: Instant,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "finalized_at")
    var finalizedAt: Instant? = null,

    @Column(name = "reverted_at")
    var revertedAt: Instant? = null,

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null,

    @Id
    @Column(name = "id")
    val id: UUID = UUID.randomUUID(),
) {
    /** True when no terminal column has been set — the change is in revert window. */
    fun isActive(): Boolean = finalizedAt == null && revertedAt == null && revokedAt == null
}

@Repository
interface PendingEmailChangeRepository : JpaRepository<PendingEmailChange, UUID> {

    /**
     * Find the user's currently-active pending change (at most one — guarded by
     * the partial unique index on `new_email`).
     */
    @Query(
        """
        SELECT p FROM PendingEmailChange p
         WHERE p.user.id = :userId
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
        """,
    )
    fun findActiveByUserId(@Param("userId") userId: UUID): PendingEmailChange?

    /**
     * Most recent successful change (any terminal state). Used to enforce the
     * 48-hour cooldown — query orders by createdAt DESC and returns the latest.
     */
    @Query(
        """
        SELECT p FROM PendingEmailChange p
         WHERE p.user.id = :userId
         ORDER BY p.createdAt DESC
        """,
    )
    fun findLatestByUserId(@Param("userId") userId: UUID, pageable: org.springframework.data.domain.Pageable): List<PendingEmailChange>

    /**
     * Atomic single-use revert. The UPDATE-RETURNING semantics (translated by JPA
     * into UPDATE ... where matching ... RETURNING) guarantees TOCTOU-safety:
     * two concurrent revert requests for the same token race on this UPDATE; the
     * second returns 0 rows affected and the caller surfaces 410 Gone.
     *
     * Filters by hash + active terminal state + window-not-expired. Stamps
     * `revertedAt = :now` and returns the count of rows updated (0 or 1).
     */
    @Modifying
    @Transactional
    @Query(
        """
        UPDATE PendingEmailChange p
           SET p.revertedAt = :now
         WHERE p.revertTokenHash = :tokenHash
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
           AND p.revertExpiresAt > :now
        """,
    )
    fun consumeRevertAtomic(
        @Param("tokenHash") tokenHash: String,
        @Param("now") now: Instant,
    ): Int

    /**
     * Lookup-only by token hash (no consume). Used by GET /revert?token=... to
     * render the confirm page without burning the token (defeats mailbox-scanner
     * pre-fetch consuming the single-use token).
     */
    @Query(
        """
        SELECT p FROM PendingEmailChange p
         WHERE p.revertTokenHash = :tokenHash
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
           AND p.revertExpiresAt > :now
        """,
    )
    fun findActiveRevertable(
        @Param("tokenHash") tokenHash: String,
        @Param("now") now: Instant,
    ): PendingEmailChange?

    /**
     * Daily reaper — marks expired rows finalized. Returns count for ops dashboards.
     */
    @Modifying
    @Transactional
    @Query(
        """
        UPDATE PendingEmailChange p
           SET p.finalizedAt = :now
         WHERE p.revertExpiresAt < :now
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
        """,
    )
    fun finalizeExpired(@Param("now") now: Instant): Int

    /**
     * All rows for [userId] regardless of terminal state. Used by
     * [com.qleex.users.DataExportCollector] for 152-ФЗ ст. 14 export
     * (subject access right to all stored PII). Stage 3 review C2 — closes
     * the asymmetry where phone-pending was exportable but email-pending
     * wasn't.
     */
    @Query(
        """
        SELECT p FROM PendingEmailChange p
         WHERE p.user.id = :userId
         ORDER BY p.createdAt DESC
        """,
    )
    fun findAllByUserId(@Param("userId") userId: UUID): List<PendingEmailChange>

    /**
     * Hard-delete every row for [userId]. Called from
     * [com.qleex.users.AccountDeletionService.finalizeOne] — the user-row's
     * `ON DELETE CASCADE` doesn't fire because finalisation soft-deletes
     * (sets `status=DELETED`, keeps the row for forensic continuity).
     * 152-ФЗ ст. 21 §1 requires PII erasure on subject request.
     *
     * `clearAutomatically=true` + `flushAutomatically=true` mirrors
     * UserRepository's convention (Stage 3 review C1): the bulk DML doesn't
     * touch the JPA L1 cache, so any previously-loaded PendingEmailChange
     * entity in the persistence context would otherwise stay stale for the
     * rest of the transaction.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM PendingEmailChange p WHERE p.user.id = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
