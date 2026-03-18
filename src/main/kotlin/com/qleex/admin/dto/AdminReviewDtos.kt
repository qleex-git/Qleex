package com.qleex.admin.dto

import com.qleex.reviews.entity.Review
import java.time.Instant
import java.util.UUID

data class AdminReviewDto(
    val id: UUID,
    val clientId: UUID,
    val clientName: String?,
    val masterId: UUID,
    val masterDisplayName: String,
    val rating: Int,
    val text: String?,
    val masterReply: String?,
    val moderationStatus: String,
    val moderationReason: String?,
    val moderatedBy: UUID?,
    val moderatedAt: Instant?,
    val createdAt: Instant,
) {
    companion object {
        fun from(review: Review) = AdminReviewDto(
            id = review.id!!,
            clientId = review.client.id!!,
            clientName = review.client.name,
            masterId = review.master.id!!,
            masterDisplayName = review.master.displayName,
            rating = review.rating,
            text = review.text,
            masterReply = review.masterReply,
            moderationStatus = review.moderationStatus.name,
            moderationReason = review.moderationReason,
            moderatedBy = review.moderatedBy,
            moderatedAt = review.moderatedAt,
            createdAt = review.createdAt,
        )
    }
}
