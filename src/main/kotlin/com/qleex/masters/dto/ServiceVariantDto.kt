package com.qleex.masters.dto

import com.qleex.masters.entity.ServiceVariant
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.util.UUID

data class ServiceVariantDto(
    val id: UUID,
    val name: String,
    /** Price in rubles. API convention: money is exposed in rubles, stored in kopecks (Long). */
    val price: Long,
    val durationMinutes: Int,
    val sortOrder: Int,
) {
    companion object {
        fun from(v: ServiceVariant) = ServiceVariantDto(
            id = v.id!!, name = v.name, price = v.priceKopecks / 100,
            durationMinutes = v.durationMinutes, sortOrder = v.sortOrder,
        )
    }
}

data class CreateServiceVariantDto(
    @field:NotBlank @field:Size(max = 100) val name: String,
    @field:Min(1) val price: Long,
    @field:Positive @field:Max(480) val durationMinutes: Int,
)
