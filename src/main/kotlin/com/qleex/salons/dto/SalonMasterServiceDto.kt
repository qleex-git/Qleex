package com.qleex.salons.dto

import com.qleex.salons.entity.SalonMasterService
import java.util.UUID

data class SalonMasterServiceDto(
    val id: UUID?,
    val salonServiceId: UUID,
    val name: String,
    val priceKopecks: Int,
    val durationMinutes: Int,
    val priceOverride: Int?,
    val durationOverride: Int?,
) {
    companion object {
        fun from(s: SalonMasterService) = SalonMasterServiceDto(
            id = s.id,
            salonServiceId = s.salonService.id!!,
            name = s.name(),
            priceKopecks = s.effectivePriceKopecks(),
            durationMinutes = s.effectiveDurationMinutes(),
            priceOverride = s.priceKopecksOverride?.let { it / 100 },
            durationOverride = s.durationMinutesOverride,
        )
    }
}
