package com.qleex.admin.dto

import java.util.UUID

data class ToggleFeaturedDto(val featured: Boolean)

data class FeaturedMasterDto(
    val masterId: UUID,
    val isFeatured: Boolean,
)
