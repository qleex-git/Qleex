package com.qleex.salons.dto

import com.qleex.salons.entity.SalonMasterService
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class SalonMasterServiceDto(
    val id: UUID? = null,
    @field:NotBlank @field:Size(max = 200) val name: String,
    @field:Min(0) val priceKopecks: Int,
    @field:Min(5) val durationMinutes: Int = 60,
) {
    companion object {
        fun from(s: SalonMasterService) = SalonMasterServiceDto(
            id = s.id,
            name = s.name,
            priceKopecks = s.priceKopecks,
            durationMinutes = s.durationMinutes,
        )
    }
}
