package com.qleex.support.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size

data class RateTicketDto(
    @field:Min(1) @field:Max(5) val score: Int,
    @field:Size(max = 1000) val comment: String? = null,
)
