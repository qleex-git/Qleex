package com.qleex.salons.dto

import com.qleex.common.validation.ValidPublicUrl
import jakarta.validation.constraints.Size

data class UpdateSalonDto(
    val name: String? = null,
    @field:Size(max = 2048) @field:ValidPublicUrl
    val logoUrl: String? = null,
    val primaryColor: String? = null,
    val description: String? = null,
)
