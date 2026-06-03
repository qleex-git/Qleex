package com.qleex.auth.magiclink

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface MagicLinkTokenRepository : JpaRepository<MagicLinkToken, UUID> {

    /**
     * Pessimistic-write lock the row for the single-use consume: concurrent
     * verifies of the same token serialise here, so only the first sees
     * `consumedAt IS NULL` and wins. Mirrors OtpCodeService's
     * findLatestUnverifiedForUpdate pattern.
     */
    // ORDER BY + LIMIT 1: the unique index makes >1 row impossible in normal
    // operation, but if a dirty/duplicate row ever existed (rollback, test state)
    // a bare query would throw NonUniqueResultException → 500 (a state-disclosure
    // deviation from the uniform 401). LIMIT 1 degrades gracefully. Mirrors
    // OtpCodeRepository.findLatestUnverifiedForUpdate.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM MagicLinkToken t WHERE t.tokenHash = :tokenHash ORDER BY t.createdAt DESC LIMIT 1")
    fun findByTokenHashForUpdate(@Param("tokenHash") tokenHash: String): MagicLinkToken?

    fun countByIdentifierAndCreatedAtAfter(identifier: String, since: Instant): Long

    fun findFirstByIdentifierOrderByCreatedAtDesc(identifier: String): MagicLinkToken?

    /**
     * Cleanup sweep — by created_at so it never deletes a row still inside the
     * rate-limit / cooldown window (those are keyed on created_at). Expired rows
     * within the window stay, but are harmless: consume() rejects on expiry.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM MagicLinkToken t WHERE t.createdAt < :cutoff")
    fun deleteCreatedBefore(@Param("cutoff") cutoff: Instant): Int

    /** Immediate erasure on account deletion (152-ФЗ ст. 21) — by identifier. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM MagicLinkToken t WHERE t.identifier IN :identifiers")
    fun deleteByIdentifierIn(@Param("identifiers") identifiers: Collection<String>): Int

    /** Cancel a just-issued token whose email failed to send (frees cooldown/quota). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM MagicLinkToken t WHERE t.tokenHash = :tokenHash")
    fun deleteByTokenHash(@Param("tokenHash") tokenHash: String): Int
}
