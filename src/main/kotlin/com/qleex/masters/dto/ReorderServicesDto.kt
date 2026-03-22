package com.qleex.masters.dto

import jakarta.validation.constraints.Size
import java.util.UUID

data class ReorderServicesDto(
    @field:Size(min = 1, max = 50) val serviceIds: List<UUID>,
)
