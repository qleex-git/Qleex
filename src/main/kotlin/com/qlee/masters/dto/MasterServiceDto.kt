package com.qlee.masters.dto

import com.qlee.masters.entity.MasterService
import java.util.UUID

data class MasterServiceDto(
    val id: UUID,
    val name: String,
    val priceKopecks: Int,
    val durationMinutes: Int,
    val isActive: Boolean,
) {
    companion object {
        fun from(s: MasterService) = MasterServiceDto(
            id = s.id!!,
            name = s.name,
            priceKopecks = s.priceKopecks,
            durationMinutes = s.durationMinutes,
            isActive = s.isActive,
        )
    }
}
