package com.qleex.masters.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

data class UpsertMasterProfileDto(
    @field:NotBlank @field:Size(max = 100) val displayName: String,
    @field:Size(max = 2048) @field:Pattern(regexp = "^https://.+", message = "avatarUrl must be an https URL") val avatarUrl: String? = null,
    @field:Size(max = 2000) val bio: String? = null,
    @field:NotBlank @field:Size(max = 100) val city: String,
    @field:Min(0) @field:Max(168) val cancellationWindowHours: Int? = null,
    @field:Size(max = 50) val timezone: String? = null,
)
