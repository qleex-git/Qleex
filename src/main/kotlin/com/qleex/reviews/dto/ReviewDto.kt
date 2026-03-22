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
    val masterReplyEditedAt: Instant? = null,
    val moderationStatus: String? = null,
    val photos: List<ReviewPhotoDto> = emptyList(),
    val createdAt: Instant,
) {
    companion object {
        fun from(
            review: Review,
            includeModerationStatus: Boolean = false,
            photos: List<ReviewPhotoDto> = emptyList(),
        ) = ReviewDto(
            id = review.id!!,
            clientId = review.client.id!!,
            clientName = review.client.name,
            rating = review.rating,
            text = review.text,
            serviceName = review.booking.service.name,
            masterReply = review.masterReply,
            masterReplyAt = review.masterReplyAt,
            masterReplyEditedAt = review.masterReplyEditedAt,
            moderationStatus = if (includeModerationStatus) review.moderationStatus.name else null,
            photos = photos,
            createdAt = review.createdAt,
        )
    }
}
