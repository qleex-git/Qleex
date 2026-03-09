package com.qleex.reviews.dto

import com.qleex.reviews.entity.Review
import java.time.Instant
import java.util.UUID

data class ReviewDto(
    val id: UUID,
    val clientId: UUID,
    val clientName: String?,
    val rating: Int,
    val text: String?,
    val serviceName: String,
    val masterReply: String?,
    val masterReplyAt: Instant?,
    val createdAt: Instant,
) {
    companion object {
        fun from(review: Review) = ReviewDto(
            id = review.id!!,
            clientId = review.client.id!!,
            clientName = review.client.name,
            rating = review.rating,
            text = review.text,
            serviceName = review.booking.service.name,
            masterReply = review.masterReply,
            masterReplyAt = review.masterReplyAt,
            createdAt = review.createdAt,
        )
    }
}
