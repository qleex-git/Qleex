package com.qleex.salons.dto

import com.qleex.common.validation.ValidPublicUrl
import jakarta.validation.constraints.Size

data class UpdateSalonMasterDto(
    @field:Size(max = 100) val displayName: String? = null,
    @field:Size(max = 2048) @field:ValidPublicUrl val avatarUrl: String? = null,
    @field:Size(max = 2000) val bio: String? = null,
)
