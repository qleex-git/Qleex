package com.qleex.analytics.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class TrackEventDto(
    @field:NotBlank
    val eventName: String,
    val sessionId: String? = null,
    val properties: Map<String, Any?>? = null,
    val pageUrl: String? = null,
    val referrer: String? = null,
    val deviceType: String? = null,
    val platform: String? = null,
    val timestamp: Long? = null,
    val eventVersion: Int? = null,
)

data class TrackEventsDto(
    @field:Valid
    @field:Size(min = 1, max = 50)
    val events: List<TrackEventDto>,
)
