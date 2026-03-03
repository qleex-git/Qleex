package com.qleex.analytics

import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.entity.AnalyticsEvent
import com.qleex.analytics.repository.AnalyticsEventRepository
import tools.jackson.databind.ObjectMapper
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

@Service
class AnalyticsEventService(
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val objectMapper: ObjectMapper,
) {
    @Async
    fun trackEvents(
        events: List<TrackEventDto>,
        userId: UUID?,
        ipAddress: String?,
        userAgent: String?,
    ) {
        val entities = events.map { dto ->
            AnalyticsEvent(
                eventName = dto.eventName,
                userId = userId,
                sessionId = dto.sessionId,
                properties = dto.properties?.let { objectMapper.writeValueAsString(it) },
                pageUrl = dto.pageUrl,
                referrer = dto.referrer,
                deviceType = dto.deviceType,
                platform = dto.platform,
                ipAddress = ipAddress,
                userAgent = userAgent,
                createdAt = dto.timestamp?.let { Instant.ofEpochMilli(it) } ?: Instant.now(),
            )
        }
        analyticsEventRepository.saveAll(entities)
    }
}
