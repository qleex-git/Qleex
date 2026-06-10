package com.qleex.masters.dto

import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * Full ordered list of the master's portfolio photo ids — index in the list
 * becomes the new `sortOrder`. Mirrors [ReorderServicesDto]. Cap matches the
 * 20-photo portfolio limit (a little headroom).
 */
data class ReorderPortfolioDto(
    @field:Size(min = 1, max = 30) val photoIds: List<UUID>,
)
