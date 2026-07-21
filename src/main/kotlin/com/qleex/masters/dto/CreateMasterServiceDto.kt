package com.qleex.masters.dto

import com.qleex.masters.enums.ServiceCategory
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size

data class CreateMasterServiceDto(
    @field:NotBlank @field:Size(max = 200) val title: String,
    @field:Min(0) val price: Long,
    @field:Positive @field:Max(1440) val durationMinutes: Int,
    val category: ServiceCategory? = null,
    @field:Size(max = 500) val description: String? = null,
    val autoConfirm: Boolean = false,
    @field:Size(max = 1000) val aftercareText: String? = null,
    /** Rebooking cadence in DAYS. Optional — null means "not declared", never a guess. */
    @field:Min(1) @field:Max(365) val rebookIntervalDays: Int? = null,
)
