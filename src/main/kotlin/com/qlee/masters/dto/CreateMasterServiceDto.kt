package com.qlee.masters.dto

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive

data class CreateMasterServiceDto(
    @field:NotBlank val title: String,
    @field:Min(0) val price: Int,
    @field:Positive val durationMinutes: Int,
)
