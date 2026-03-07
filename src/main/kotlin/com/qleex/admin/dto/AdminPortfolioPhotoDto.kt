package com.qleex.admin.dto

import com.qleex.masters.entity.MasterPortfolioPhoto
import java.time.Instant
import java.util.UUID

data class AdminPortfolioPhotoDto(
    val id: UUID,
    val url: String,
    val thumbnailUrl: String?,
    val moderationStatus: String,
    val masterDisplayName: String,
    val masterId: UUID,
    val createdAt: Instant,
) {
    companion object {
        fun from(photo: MasterPortfolioPhoto) = AdminPortfolioPhotoDto(
            id = photo.id!!,
            url = photo.url,
            thumbnailUrl = photo.thumbnailUrl,
            moderationStatus = photo.moderationStatus.name,
            masterDisplayName = photo.master.displayName,
            masterId = photo.master.id!!,
            createdAt = photo.createdAt,
        )
    }
}
