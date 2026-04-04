package com.qleex.salons.dto

import com.qleex.common.validation.ValidPublicUrl
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

data class CreateSalonDto(
    @field:NotBlank @field:Size(max = 100)
    val name: String,
    @field:Size(max = 2048) @field:ValidPublicUrl
    val logoUrl: String? = null,
    @field:Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "primaryColor must be a hex color (#RRGGBB)")
    val primaryColor: String? = null,
    @field:Size(max = 2000)
    val description: String? = null,
)
