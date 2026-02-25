package com.qlee.users.dto

import jakarta.validation.constraints.NotBlank

data class UpdateUserDto(
    @field:NotBlank
    val name: String,
)
