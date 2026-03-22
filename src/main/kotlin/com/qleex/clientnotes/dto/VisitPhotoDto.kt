package com.qleex.clientnotes.dto

import com.qleex.clientnotes.entity.VisitPhoto
import com.qleex.clientnotes.enums.VisitPhotoType
import java.time.Instant
import java.util.UUID

data class VisitPhotoDto(
    val id: UUID,
    val bookingId: UUID,
    val type: VisitPhotoType,
    val photoUrl: String?,
    val createdAt: Instant,
) {
    companion object {
        fun from(e: VisitPhoto) = VisitPhotoDto(
            id = e.id!!, bookingId = e.booking.id!!, type = e.type, photoUrl = e.photoUrl, createdAt = e.createdAt,
        )
    }
}

data class CreateVisitPhotoDto(
    val bookingId: UUID,
    val type: VisitPhotoType,
    val contentType: String,
)

data class UploadUrlResponse(
    val uploadUrl: String,
    val photoId: UUID,
)
