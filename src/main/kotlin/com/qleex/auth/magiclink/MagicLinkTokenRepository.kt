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
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM MagicLinkToken t WHERE t.tokenHash = :tokenHash")
    fun findByTokenHashForUpdate(@Param("tokenHash") tokenHash: String): MagicLinkToken?

    fun countByIdentifierAndCreatedAtAfter(identifier: String, since: Instant): Long

    fun findFirstByIdentifierOrderByCreatedAtDesc(identifier: String): MagicLinkToken?

    /** Cleanup sweep — removes expired rows regardless of consumed state. */
    @Modifying
    @Query("DELETE FROM MagicLinkToken t WHERE t.expiresAt < :cutoff")
    fun deleteByExpiresAtBefore(@Param("cutoff") cutoff: Instant): Int

    /** Immediate erasure on account deletion (152-ФЗ ст. 21) — by identifier. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM MagicLinkToken t WHERE t.identifier IN :identifiers")
    fun deleteByIdentifierIn(@Param("identifiers") identifiers: Collection<String>): Int
}
