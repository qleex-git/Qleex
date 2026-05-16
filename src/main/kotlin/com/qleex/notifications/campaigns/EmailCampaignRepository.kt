package com.qleex.notifications.campaigns

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
interface EmailCampaignRepository : JpaRepository<EmailCampaign, UUID> {
    fun findByIdempotencyKey(idempotencyKey: UUID): EmailCampaign?

    @Query("SELECT c FROM EmailCampaign c WHERE c.status = :status ORDER BY c.createdAt DESC")
    fun findByStatus(@Param("status") status: EmailCampaignStatus, pageable: Pageable): Page<EmailCampaign>
}
