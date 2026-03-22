package com.qleex.retention

import com.qleex.bookings.NextSlotService
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.retention.dto.RebookCandidateProjection
import com.qleex.retention.dto.RebookRecommendation
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class RebookRecommendationService(
    private val nextSlotService: NextSlotService,
    private val deepLinkBuilder: DeepLinkBuilder,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun recommend(candidate: RebookCandidateProjection): RebookRecommendation {
        val serviceActive = candidate.getLastServiceActive()
        val effectiveServiceId = if (serviceActive) candidate.getLastServiceId() else null
        val effectiveServiceName = if (serviceActive) candidate.getLastServiceName() else null

        val slot = try {
            nextSlotService.findNextSlot(candidate.getMasterProfileId(), effectiveServiceId)
        } catch (e: Exception) {
            log.debug("Could not find next slot for master {}: {}", candidate.getMasterProfileId(), e.message)
            null
        }

        val url = deepLinkBuilder.masterProfileLink(
            masterId = candidate.getMasterProfileId(),
            slug = candidate.getMasterSlug(),
            rebookServiceId = effectiveServiceId,
        )

        return RebookRecommendation(
            serviceId = effectiveServiceId,
            serviceName = effectiveServiceName,
            nextSlotAt = slot?.startsAt,
            deepLinkUrl = url,
        )
    }
}
