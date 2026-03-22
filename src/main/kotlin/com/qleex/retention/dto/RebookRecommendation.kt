package com.qleex.retention.dto

import java.time.Instant
import java.util.UUID

data class RebookRecommendation(
    val serviceId: UUID?,
    val serviceName: String?,
    val nextSlotAt: Instant?,
    val deepLinkUrl: String,
)
