package com.qlee.salons.dto

import jakarta.validation.constraints.NotBlank

data class CreateSalonDto(
    @field:NotBlank
    val name: String,
    val logoUrl: String? = null,
    val primaryColor: String? = null,
)
