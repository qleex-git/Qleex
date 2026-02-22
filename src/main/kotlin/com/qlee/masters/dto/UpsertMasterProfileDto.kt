package com.qlee.masters.dto

import jakarta.validation.constraints.NotBlank

data class UpsertMasterProfileDto(
    @field:NotBlank val displayName: String,
    val avatarUrl: String? = null,
    val bio: String? = null,
    @field:NotBlank val city: String,
)
