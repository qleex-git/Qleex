package com.qleex.analytics.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

// Bean Validation caps defend the unauthenticated /api/v1/public/events endpoint from
// payload-bombing: 50 events × N kilobytes per field would otherwise reach the JSON parser
// before any service-level guard.
data class TrackEventDto(
    @field:NotBlank
    @field:Size(max = 128)
    val eventName: String,
    @field:Size(max = 128)
    val sessionId: String? = null,
    @field:Size(max = TrackEventConstraints.MAX_PROPERTY_ENTRIES)
    val properties: Map<String, Any?>? = null,
    @field:Size(max = 2048)
    val pageUrl: String? = null,
    @field:Size(max = 2048)
    val referrer: String? = null,
    @field:Size(max = 32)
    val deviceType: String? = null,
    @field:Size(max = 32)
    val platform: String? = null,
    val timestamp: Long? = null,
    val eventVersion: Int? = null,
)

data class TrackEventsDto(
    @field:Valid
    @field:Size(min = 1, max = 50)
    val events: List<TrackEventDto>,
)

object TrackEventConstraints {
    const val MAX_PROPERTY_ENTRIES = 50
    const val MAX_PROPERTY_KEY_LEN = 64
    const val MAX_PROPERTY_VALUE_LEN = 512
}
