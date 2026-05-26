package com.qleex.auth.sender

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
 * In-flight phone-change record — mirror of [com.qleex.notifications.email.PendingEmailChange].
 * Stage 3 of plan snazzy-swinging-river.md.
 *
 * Lives in three mutually-exclusive terminal states (XOR enforced by V69):
 *  - [finalizedAt] — 24h revert window expired without action; new phone permanent.
 *  - [revertedAt] — user clicked revert SMS link in time; identity rolled back.
 *  - [revokedAt] — row voluntarily cancelled. Two actors today:
 *      (a) user-driven UI cancel — audit `PHONE_CHANGE_REVOKED_BY_USER`
 *          (Stage-3 tail);
 *      (b) future support force-revoke — would audit
 *          `PHONE_CHANGE_REVOKED_BY_SUPPORT` (not yet implemented).
 *    Distinguish actors via `audit_events.action` when investigating.
 *
 * Active rows = all three terminal columns null. Two partial unique indexes:
 *  - one active revert token at a time (atomic UPDATE-RETURNING in
 *    [PendingPhoneChangeRepository.consumeRevertAtomic])
 *  - one active row per [newPhone] (prevents two users targeting same number)
 *
 * Revert window anchor is [oldPhoneAlertSentAt], NOT createdAt — defeats the
 * delay-attack where an attacker stalls confirm to extend the victim's window.
 */
@Entity
@Table(name = "pending_phone_changes")
class PendingPhoneChange(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "old_phone", nullable = false)
    val oldPhone: String,

    @Column(name = "new_phone", nullable = false)
    val newPhone: String,

    @Column(name = "revert_token_hash", nullable = false)
    val revertTokenHash: String,

    @Column(name = "old_phone_alert_sent_at", nullable = false)
    val oldPhoneAlertSentAt: Instant,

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
    fun isActive(): Boolean = finalizedAt == null && revertedAt == null && revokedAt == null
}

@Repository
interface PendingPhoneChangeRepository : JpaRepository<PendingPhoneChange, UUID> {

    @Query(
        """
        SELECT p FROM PendingPhoneChange p
         WHERE p.user.id = :userId
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
           AND p.revertExpiresAt > :now
        """,
    )
    fun findActiveByUserId(
        @Param("userId") userId: UUID,
        @Param("now") now: Instant,
    ): PendingPhoneChange?

    @Query(
        """
        SELECT p FROM PendingPhoneChange p
         WHERE p.user.id = :userId
         ORDER BY p.createdAt DESC
        """,
    )
    fun findLatestByUserId(
        @Param("userId") userId: UUID,
        pageable: org.springframework.data.domain.Pageable,
    ): List<PendingPhoneChange>

    /**
     * Atomic single-use revert. Two concurrent requests for the same token race
     * on the UPDATE; the second returns 0 rows affected and the caller surfaces
     * 410 Gone. Filters by hash + active + window-not-expired.
     */
    @Modifying
    @Transactional
    @Query(
        """
        UPDATE PendingPhoneChange p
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
     * Lookup-only by token hash (no consume) — for the GET revert page that
     * renders the confirm UI without burning the token. Defeats mailbox-scanner
     * style pre-fetch consuming the single-use token (SMS-link-preview clients
     * occasionally HEAD/GET the link too).
     */
    @Query(
        """
        SELECT p FROM PendingPhoneChange p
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
    ): PendingPhoneChange?

    @Modifying
    @Transactional
    @Query(
        """
        UPDATE PendingPhoneChange p
           SET p.finalizedAt = :now
         WHERE p.revertExpiresAt < :now
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
        """,
    )
    fun finalizeExpired(@Param("now") now: Instant): Int

    /**
     * Atomic single-use cancel — called from the authenticated profile UI
     * when the user wants to back out of their own change within the 24h
     * window WITHOUT having to find the revert SMS. Two concurrent races:
     *  - User clicks Cancel in tab 1 + SMS-link revert click in tab 2 →
     *    one wins, the other returns 0 (treated as already-cancelled).
     *  - User clicks Cancel + the cleanup scheduler finalizes the row →
     *    cleanup only fires after `revert_expires_at < now`, so within
     *    the 24h window only the user-cancel can win.
     * Distinct from `consumeRevertAtomic` by terminal column: `revokedAt`
     * vs `revertedAt`. Audit trail (`PHONE_CHANGE_REVOKED_BY_USER` vs
     * `PHONE_CHANGE_REVERTED`) preserves the operator/incident-response
     * distinction between voluntary self-correction (UI) and
     * attack-recovery (SMS-link).
     */
    @Modifying
    @Transactional
    @Query(
        """
        UPDATE PendingPhoneChange p
           SET p.revokedAt = :now
         WHERE p.user.id = :userId
           AND p.finalizedAt IS NULL
           AND p.revertedAt IS NULL
           AND p.revokedAt IS NULL
           AND p.revertExpiresAt > :now
        """,
    )
    fun cancelActiveByUserId(
        @Param("userId") userId: UUID,
        @Param("now") now: Instant,
    ): Int

    /**
     * All rows for [userId] regardless of terminal state. Used by
     * [com.qleex.users.DataExportCollector] for 152-ФЗ ст. 14 export (subject
     * has access right to all stored PII attached to them) and by tests.
     */
    @Query(
        """
        SELECT p FROM PendingPhoneChange p
         WHERE p.user.id = :userId
         ORDER BY p.createdAt DESC
        """,
    )
    fun findAllByUserId(@Param("userId") userId: UUID): List<PendingPhoneChange>

    /**
     * Hard-delete every row for [userId]. Called from
     * [com.qleex.users.AccountDeletionService.finalizeOne] — the user-row's
     * `ON DELETE CASCADE` doesn't fire because finalisation soft-deletes
     * (sets `status=DELETED`, keeps the row). 152-ФЗ ст. 21 §1 requires PII
     * erasure on subject request.
     *
     * `clearAutomatically=true` + `flushAutomatically=true` mirrors
     * UserRepository's convention (Stage 3 review M1): the bulk DML doesn't
     * touch the JPA L1 cache, so any previously-loaded PendingPhoneChange
     * entity in the persistence context would otherwise stay stale for the
     * rest of the transaction.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM PendingPhoneChange p WHERE p.user.id = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
