package com.qleex.reviews.repository

import com.qleex.reviews.entity.ReviewPhoto
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ReviewPhotoRepository : JpaRepository<ReviewPhoto, UUID> {
    fun findByReviewIdOrderBySortOrder(reviewId: UUID): List<ReviewPhoto>
    fun countByReviewId(reviewId: UUID): Int
    fun findByIdAndReviewId(id: UUID, reviewId: UUID): ReviewPhoto?
    fun findAllByReviewIdIn(reviewIds: Collection<UUID>): List<ReviewPhoto>
}
