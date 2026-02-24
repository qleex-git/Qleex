package com.qlee.masters.dto

import com.qlee.masters.entity.MasterService
import java.util.UUID

data class MasterServiceDto(
    val id: UUID,
    val title: String,
    val price: Int,
    val durationMinutes: Int,
    val isActive: Boolean,
) {
    companion object {
        fun from(s: MasterService) = MasterServiceDto(
            id = s.id!!,
            title = s.name,
            price = s.priceKopecks / 100,
            durationMinutes = s.durationMinutes,
            isActive = s.isActive,
        )
    }
}
