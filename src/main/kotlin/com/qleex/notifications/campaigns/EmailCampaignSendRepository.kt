package com.qleex.notifications.campaigns

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
interface EmailCampaignSendRepository : JpaRepository<EmailCampaignSend, UUID> {
    fun countByCampaignIdAndStatus(campaignId: UUID, status: EmailCampaignSendStatus): Long
    fun existsByCampaignIdAndUserId(campaignId: UUID, userId: UUID): Boolean
}
