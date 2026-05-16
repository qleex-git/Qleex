package com.qleex.notifications.campaigns

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
interface EmailCampaignRepository : JpaRepository<EmailCampaign, UUID> {
    fun findByIdempotencyKey(idempotencyKey: UUID): EmailCampaign?

    @Query("SELECT c FROM EmailCampaign c WHERE c.status = :status ORDER BY c.createdAt DESC")
    fun findByStatus(@Param("status") status: EmailCampaignStatus, pageable: Pageable): Page<EmailCampaign>

    /**
     * Pessimistic-write lookup — used by mutation paths (update / delete /
     * schedule) so the DRAFT-mutability gate can't race against a
     * concurrent B3 `/schedule` flipping DRAFT→SCHEDULED. Mirrors
     * `BookingRepository.findByIdForUpdate`.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM EmailCampaign c WHERE c.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): EmailCampaign?

    /**
     * Atomic +1 on `delivered_count`. Used by the worker after each
     * successful send to avoid lost-update under parallel campaign-
     * executor threads. Bypasses JPA's load-modify-save cycle on
     * purpose — the row may be locked by another concurrent send.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE EmailCampaign c SET c.deliveredCount = c.deliveredCount + 1 WHERE c.id = :id")
    fun incrementDeliveredCount(@Param("id") id: UUID): Int

    /**
     * Atomic +1 on `bounce_count`. Used by [EmailCampaignAutoPauseService]
     * from the Postbox webhook hot path — must NOT block on a row lock
     * held by another bounce/complaint event landing concurrently.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE EmailCampaign c SET c.bounceCount = c.bounceCount + 1 WHERE c.id = :id")
    fun incrementBounceCount(@Param("id") id: UUID): Int

    /**
     * Atomic +1 on `complaint_count`. See [incrementBounceCount].
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE EmailCampaign c SET c.complaintCount = c.complaintCount + 1 WHERE c.id = :id")
    fun incrementComplaintCount(@Param("id") id: UUID): Int
}
