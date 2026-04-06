package com.qleex.salons.dto

import jakarta.validation.constraints.Future
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.util.UUID

data class CreateSalonBookingDto(
    @field:NotNull val salonId: UUID,
    @field:NotNull val salonMasterId: UUID,
    @field:NotNull val salonMasterServiceId: UUID,
    @field:NotNull @field:Future val startsAt: Instant,
    val clientRequest: String? = null,
)
