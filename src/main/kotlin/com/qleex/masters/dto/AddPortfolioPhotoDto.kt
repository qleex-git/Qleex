package com.qleex.masters.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class AddPortfolioPhotoDto(
    @field:NotBlank @field:Size(max = 2048) val url: String,
    val sortOrder: Int = 0,
    // Set when uploaded via presigned URL — triggers async image processing
    val storageKey: String? = null,
    // Optional link to a master service (shoppable portfolio)
    val serviceId: UUID? = null,
)
