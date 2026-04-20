package com.qleex.salons.dto

import com.qleex.salons.entity.SalonMasterService
import java.util.UUID

data class SalonMasterServiceDto(
    val id: UUID?,
    val salonServiceId: UUID,
    val name: String,
    /** Effective price in rubles. API convention: money is exposed in rubles, stored in kopecks. */
    val price: Int,
    val durationMinutes: Int,
    /** Master-specific price override in rubles, or null when using the salon catalog price. */
    val priceOverride: Int?,
    val durationOverride: Int?,
) {
    companion object {
        fun from(s: SalonMasterService) = SalonMasterServiceDto(
            id = s.id,
            salonServiceId = s.salonService.id!!,
            name = s.name(),
            price = (s.effectivePriceKopecks() / 100).toInt(),
            durationMinutes = s.effectiveDurationMinutes(),
            priceOverride = s.priceKopecksOverride?.let { (it / 100).toInt() },
            durationOverride = s.durationMinutesOverride,
        )
    }
}
