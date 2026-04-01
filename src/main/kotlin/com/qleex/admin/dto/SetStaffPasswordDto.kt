package com.qleex.admin.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class SetStaffPasswordDto(
    @field:NotBlank
    @field:Size(min = 12, max = 128)
    val password: String,

    @field:NotBlank
    @field:Size(min = 5)
    val reason: String,
)
