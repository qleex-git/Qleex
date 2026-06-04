package com.qleex.auth.staffinvite

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface StaffInviteTokenRepository : JpaRepository<StaffInviteToken, UUID> {

    /** Pessimistic-write lock for the single-use consume (mirrors MagicLinkTokenRepository). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM StaffInviteToken t WHERE t.tokenHash = :tokenHash ORDER BY t.createdAt DESC LIMIT 1")
    fun findByTokenHashForUpdate(@Param("tokenHash") tokenHash: String): StaffInviteToken?

    fun findFirstByIdentifierOrderByCreatedAtDesc(identifier: String): StaffInviteToken?

    /** Supersede prior invites for an email (reinvite/revoke). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM StaffInviteToken t WHERE t.identifier = :identifier")
    fun deleteByIdentifier(@Param("identifier") identifier: String): Int

    /** Cleanup sweep by created_at. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM StaffInviteToken t WHERE t.createdAt < :cutoff")
    fun deleteCreatedBefore(@Param("cutoff") cutoff: Instant): Int
}
