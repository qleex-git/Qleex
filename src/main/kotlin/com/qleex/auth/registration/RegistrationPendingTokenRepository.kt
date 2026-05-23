package com.qleex.auth.registration

import com.qleex.auth.AccountContext
import com.qleex.users.enums.AuthProvider
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface RegistrationPendingTokenRepository : JpaRepository<RegistrationPendingToken, UUID> {

    fun findByTokenHash(tokenHash: String): RegistrationPendingToken?

    /**
     * Compare-and-set consume: atomically marks a row as consumed iff it is
     * still unconsumed. Returns the number of rows affected — caller treats
     * `0` as "already consumed OR concurrently consumed by another thread".
     */
    @Modifying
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
    @Modifying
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
     * Cleanup scheduler bulk-delete: expired-and-unconsumed across all
     * identifiers. Audit row written by caller with count + byProvider
     * breakdown.
     */
    @Modifying
    @Query(
        "DELETE FROM RegistrationPendingToken t WHERE t.consumedAt IS NULL AND t.expiresAt < :now"
    )
    fun deleteAllExpired(@Param("now") now: Instant): Int

    /**
     * Audit-row metadata enrichment for cleanup: byProvider breakdown +
     * oldest-age hours. Cheap aggregate; only called when bulk delete returns
     * non-zero count.
     */
    @Query(
        "SELECT t.provider AS provider, COUNT(t.id) AS count, MIN(t.createdAt) AS oldest " +
            "FROM RegistrationPendingToken t WHERE t.consumedAt IS NULL AND t.expiresAt < :now " +
            "GROUP BY t.provider"
    )
    fun aggregateExpired(@Param("now") now: Instant): List<ExpiredAggregateRow>

    interface ExpiredAggregateRow {
        fun getProvider(): AuthProvider
        fun getCount(): Long
        fun getOldest(): Instant
    }

    /**
     * Total unconsumed-and-still-live row count — published as a Micrometer
     * gauge for the `RegistrationPendingRunaway` Prometheus alert.
     */
    @Query("SELECT COUNT(t) FROM RegistrationPendingToken t WHERE t.consumedAt IS NULL")
    fun countLiveUnconsumed(): Long
}
