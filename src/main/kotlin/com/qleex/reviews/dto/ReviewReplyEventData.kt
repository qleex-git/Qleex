package com.qleex.reviews.dto

import java.util.UUID

data class ReviewReplyEventData(
    val reviewId: UUID,
    val clientId: UUID,
    val clientChatId: Long?,
    val masterDisplayName: String,
    val serviceName: String,
)
