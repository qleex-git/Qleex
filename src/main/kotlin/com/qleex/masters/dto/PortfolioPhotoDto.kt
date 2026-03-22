package com.qleex.masters.dto

import com.qleex.masters.entity.MasterPortfolioPhoto
import java.util.UUID

data class PortfolioPhotoDto(
    val id: UUID,
    val url: String,
    val thumbnailUrl: String?,
    val mediumUrl: String?,
    val sortOrder: Int,
    val moderationStatus: String,
    val serviceId: UUID? = null,
    val serviceTitle: String? = null,
) {
    companion object {
        fun from(p: MasterPortfolioPhoto) = PortfolioPhotoDto(
            id = p.id!!,
            url = p.url,
            thumbnailUrl = p.thumbnailUrl,
            mediumUrl = p.mediumUrl,
            sortOrder = p.sortOrder,
            moderationStatus = p.moderationStatus.name,
            serviceId = p.service?.id,
            serviceTitle = p.service?.name,
        )
    }
}
