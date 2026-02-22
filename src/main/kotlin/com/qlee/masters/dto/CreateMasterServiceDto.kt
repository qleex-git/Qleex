package com.qlee.masters.dto

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive

data class CreateMasterServiceDto(
    @field:NotBlank val name: String,
    @field:Min(0) val priceKopecks: Int,
    @field:Positive val durationMinutes: Int,
)
