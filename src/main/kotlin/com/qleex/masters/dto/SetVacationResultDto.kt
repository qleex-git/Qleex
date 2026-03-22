package com.qleex.masters.dto

import java.util.UUID

data class SetVacationResultDto(
    val profile: MasterProfileDto,
    val affectedBookingsCount: Int,
    val cancelledBookingIds: List<UUID> = emptyList(),
)
