package com.qleex.reviews.dto

import com.qleex.reviews.entity.ReviewPhoto
import java.util.UUID

data class ReviewPhotoDto(
    val id: UUID,
    val photoUrl: String,
    val sortOrder: Int,
) {
    companion object {
        fun from(photo: ReviewPhoto) = ReviewPhotoDto(
            id = photo.id!!,
            photoUrl = photo.photoUrl,
            sortOrder = photo.sortOrder,
        )
    }
}
