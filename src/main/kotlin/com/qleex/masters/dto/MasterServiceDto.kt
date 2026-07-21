package com.qleex.masters.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.ServiceCategory
import java.util.UUID

data class MasterServiceDto(
    val id: UUID,
    val title: String,
    /** Price in rubles. API convention: money is exposed in rubles, stored in kopecks (Long). */
    val price: Long,
    val durationMinutes: Int,
    @get:JsonProperty("active") val isActive: Boolean,
    val category: ServiceCategory? = null,
    val description: String? = null,
    val sortOrder: Int = 0,
    val autoConfirm: Boolean = false,
    val aftercareText: String? = null,
    /** Rebooking cadence in DAYS. Null = the master has not declared one. */
    val rebookIntervalDays: Int? = null,
    val variants: List<ServiceVariantDto> = emptyList(),
    val hasIntakeForm: Boolean = false,
) {
    companion object {
        fun from(s: MasterService, variants: List<ServiceVariantDto> = emptyList(), hasIntakeForm: Boolean = false) = MasterServiceDto(
            id = s.id!!,
            title = s.name,
            price = s.priceKopecks / 100,
            durationMinutes = s.durationMinutes,
            isActive = s.isActive,
            category = s.category,
            description = s.description,
            sortOrder = s.sortOrder,
            autoConfirm = s.autoConfirm,
            aftercareText = s.aftercareText,
            rebookIntervalDays = s.rebookIntervalDays,
            variants = variants,
            hasIntakeForm = hasIntakeForm,
        )
    }
}
