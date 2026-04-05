package com.qleex.masters.dto

import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.salons.entity.SalonMasterTimeBlock
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class TimeBlockDto(
    val id: UUID,
    val startsAt: Instant,
    val endsAt: Instant,
    val reason: String?,
) {
    companion object {
        fun from(e: MasterTimeBlock) = TimeBlockDto(id = e.id!!, startsAt = e.startsAt, endsAt = e.endsAt, reason = e.reason)
        fun from(e: SalonMasterTimeBlock) = TimeBlockDto(id = e.id!!, startsAt = e.startsAt, endsAt = e.endsAt, reason = e.reason)
    }
}

data class CreateTimeBlockDto(
    val startsAt: Instant,
    val endsAt: Instant,
    @field:Size(max = 100) val reason: String? = null,
)
