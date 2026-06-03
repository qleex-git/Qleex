package com.qleex.auth.registration

import com.qleex.users.enums.AuthProvider
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface RegistrationPendingTokenRepository : JpaRepository<RegistrationPendingToken, UUID> {

    /**
     * PESSIMISTIC_WRITE so concurrent `/complete` calls for the same token serialise
     * at the row level — making the consumed/expired pre-checks meaningful rather than
     * relying solely on the markConsumed compare-and-set. Mirrors
     * MagicLinkTokenRepository.findByTokenHashForUpdate. Caller is @Transactional.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM RegistrationPendingToken t WHERE t.tokenHash = :tokenHash")
    fun findByTokenHashForUpdate(@Param("tokenHash") tokenHash: String): RegistrationPendingToken?

    /**
     * Compare-and-set consume: atomically marks a row as consumed iff it is
     * still unconsumed. Returns the number of rows affected — caller treats
     * `0` as "already consumed OR concurrently consumed by another thread".
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE RegistrationPendingToken t SET t.consumedAt = :now " +
            "WHERE t.id = :id AND t.consumedAt IS NULL"
    )
    fun markConsumed(@Param("id") id: UUID, @Param("now") now: Instant): Int

    /**
     * Invalidate-on-reissue: when the same identifier requests a new OTP
     * before completing consent, mark all live pending rows as consumed so
     * the UNIQUE partial index (provider, provider_user_id) WHERE consumed_at
     * IS NULL doesn't block insert of the new pending row.
     *
     * Returns count of rows affected — used by the service for audit metadata.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE RegistrationPendingToken t SET t.consumedAt = :now " +
            "WHERE t.provider = :provider AND t.providerUserId = :providerUserId AND t.consumedAt IS NULL"
    )
    fun invalidateLiveForIdentifier(
        @Param("provider") provider: AuthProvider,
        @Param("providerUserId") providerUserId: String,
        @Param("now") now: Instant,
    ): Int

    /**
     * Lazy purge — defence-in-depth against scheduler drift. Called by
     * [RegistrationPendingTokenService.issue] to remove expired-and-unconsumed
     * rows for the same identifier before insert. Hard delete (ПДн minimisation).
     */
    @Modifying
    @Query(
        "DELETE FROM RegistrationPendingToken t " +
            "WHERE t.provider = :provider AND t.providerUserId = :providerUserId " +
            "AND t.consumedAt IS NULL AND t.expiresAt < :now"
    )
    fun deleteExpiredForIdentifier(
        @Param("provider") provider: AuthProvider,
        @Param("providerUserId") providerUserId: String,
        @Param("now") now: Instant,
    ): Int

    /**
     * Cleanup scheduler bulk-delete with provider + createdAt RETURNING so
     * the caller can build accurate `byProvider` audit metadata WITHOUT a
     * separate aggregate SELECT that races with concurrent `/complete`
     * traffic (which would consume some rows between SELECT and DELETE,
     * inflating the audit's byProvider counts vs the actual deleted count).
     *
     * Uses `nativeQuery=true` because JPQL DELETE does not support RETURNING.
     */
    @Modifying
    @Query(
        value = "DELETE FROM registration_pending_tokens " +
            "WHERE consumed_at IS NULL AND expires_at < :now " +
            "RETURNING provider, created_at",
        nativeQuery = true,
    )
    fun deleteExpiredReturning(@Param("now") now: Instant): List<Array<Any>>

    /** Plain count of unconsumed-and-still-active rows — backs the
     * `RegistrationPendingTokenMetrics` gauge. Filtered to non-expired so
     * the alert `RegistrationPendingRunaway` doesn't false-positive on
     * scheduler delays accumulating expired rows. */
    @Query("SELECT COUNT(t) FROM RegistrationPendingToken t WHERE t.consumedAt IS NULL AND t.expiresAt >= :now")
    fun countLiveActive(@Param("now") now: Instant): Long

    /**
     * Hard-delete consumed-and-aged rows. Originally consumed rows were
     * never purged — only `consumed_at IS NULL` rows were eligible — which
     * meant every successful registration AND every "user reloaded the tab"
     * invalidation left a row containing the normalised phone / email
     * (provider_user_id) in the table forever. That's an unbounded ПДн
     * growth violation under 152-ФЗ ст.21 retention principles.
     *
     * The grace window exists so a forensic operator can still look up
     * "how did this user register" for ~24h after the fact (e.g. for a
     * support ticket about a botched signup). After the grace, the row is
     * deleted; the audit-events trail (REGISTRATION_PENDING_ISSUED /
     * _COMPLETED with masked identifier) remains as the durable record.
     *
     * Returns the count of consumed rows deleted — caller adds to the
     * scheduler audit row so the byProvider metric still nets correct.
     */
    @Modifying
    @Query(
        value = "DELETE FROM registration_pending_tokens " +
            "WHERE consumed_at IS NOT NULL AND consumed_at < :cutoff",
        nativeQuery = true,
    )
    fun deleteConsumedBefore(@Param("cutoff") cutoff: Instant): Int
}
