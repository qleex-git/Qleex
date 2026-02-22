package com.qlee.masters.dto

import com.qlee.masters.entity.MasterPortfolioPhoto
import java.util.UUID

data class PortfolioPhotoDto(
    val id: UUID,
    val url: String,
    val sortOrder: Int,
) {
    companion object {
        fun from(p: MasterPortfolioPhoto) = PortfolioPhotoDto(
            id = p.id!!,
            url = p.url,
            sortOrder = p.sortOrder,
        )
    }
}
