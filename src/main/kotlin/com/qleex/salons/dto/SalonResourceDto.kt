package com.qleex.salons.dto

import com.qleex.salons.entity.SalonResource
import com.qleex.salons.enums.SalonResourceKind
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class SalonResourceDto(
    val id: UUID,
    val name: String,
    val kind: SalonResourceKind,
    val sortOrder: Int,
    val active: Boolean,
) {
    companion object {
        fun from(r: SalonResource) = SalonResourceDto(
            id = r.id!!,
            name = r.name,
            kind = r.kind,
            sortOrder = r.sortOrder,
            active = r.isActive,
        )
    }
}

data class CreateSalonResourceDto(
    @field:NotBlank @field:Size(max = 100) val name: String,
    val kind: SalonResourceKind = SalonResourceKind.ROOM,
)

data class UpdateSalonResourceDto(
    @field:Size(max = 100) val name: String? = null,
    val kind: SalonResourceKind? = null,
    val active: Boolean? = null,
)

/** Assign ([salonResourceId] set) or clear (null) the resource a booking occupies. */
data class SetBookingResourceDto(
    val salonResourceId: UUID? = null,
)
