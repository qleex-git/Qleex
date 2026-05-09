package com.qleex.legal.dto

import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size
import java.util.UUID

data class RecordAcceptancesRequest(
    @field:NotEmpty(message = "documentIds must not be empty")
    @field:Size(max = 16, message = "cannot accept more than 16 documents at once")
    val documentIds: List<UUID>,
)
