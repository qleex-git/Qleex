package com.qleex.notifications.campaigns

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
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
}
