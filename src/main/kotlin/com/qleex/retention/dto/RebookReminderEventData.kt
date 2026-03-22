package com.qleex.retention.dto

import java.time.Instant
import java.util.UUID

data class RebookReminderEventData(
    val reminderId: UUID,
    val clientId: UUID,
    val clientChatId: Long?,
    val clientTimezone: String?,
    val masterId: UUID,
    val masterProfileId: UUID,
    val masterDisplayName: String,
    val masterSlug: String?,
    val serviceId: UUID?,
    val serviceName: String?,
    val nextSlotAt: Instant?,
    val overdueDays: Int,
    val masterTimezone: String,
    val deepLinkUrl: String,
)
