package com.qleex.salons.dto

import com.qleex.masters.enums.ServiceCategory
import com.qleex.salons.entity.SalonService
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class SalonServiceDto(
    val id: UUID,
    val title: String,
    val price: Int,
    val durationMinutes: Int,
    val category: ServiceCategory?,
    val description: String?,
    val autoConfirm: Boolean,
    val aftercareText: String?,
    val sortOrder: Int,
    val active: Boolean,
) {
    companion object {
        fun from(s: SalonService) = SalonServiceDto(
            id = s.id!!,
            title = s.name,
            price = (s.priceKopecks / 100).toInt(),
            durationMinutes = s.durationMinutes,
            category = s.category,
            description = s.description,
            autoConfirm = s.autoConfirm,
            aftercareText = s.aftercareText,
            sortOrder = s.sortOrder,
            active = s.isActive,
        )
    }
}

data class CreateSalonServiceDto(
    @field:NotBlank @field:Size(max = 200) val title: String,
    @field:Min(0) val price: Int,
    @field:Min(5) val durationMinutes: Int = 60,
    val category: ServiceCategory? = null,
    @field:Size(max = 1000) val description: String? = null,
    val autoConfirm: Boolean = false,
    @field:Size(max = 2000) val aftercareText: String? = null,
)

data class UpdateSalonServiceDto(
    @field:Size(max = 200) val title: String? = null,
    @field:Min(0) val price: Int? = null,
    @field:Min(5) val durationMinutes: Int? = null,
    val category: ServiceCategory? = null,
    @field:Size(max = 1000) val description: String? = null,
    val autoConfirm: Boolean? = null,
    @field:Size(max = 2000) val aftercareText: String? = null,
    val sortOrder: Int? = null,
)

data class AssignSalonServiceDto(
    val salonServiceId: UUID,
    @field:Min(0) val priceOverride: Int? = null,
    @field:Min(5) val durationOverride: Int? = null,
)
