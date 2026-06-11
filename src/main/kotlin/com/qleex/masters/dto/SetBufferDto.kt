package com.qleex.masters.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min

/** Request body for the targeted buffer-only update (PUT /app/masters/me/buffer). */
data class SetBufferDto(
    @field:Min(0) @field:Max(120)
    val bufferMinutes: Int,
)
