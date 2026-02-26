package com.qlee.masters.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank

data class UpsertMasterProfileDto(
    @field:NotBlank val displayName: String,
    val avatarUrl: String? = null,
    val bio: String? = null,
    @field:NotBlank val city: String,
    @field:Min(0) @field:Max(168) val cancellationWindowHours: Int? = null,
    val timezone: String? = null,
)
