package com.qleex.admin.dto

import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.ServiceCategory
import java.time.Instant
import java.util.UUID

// === Request DTOs ===

data class SetServiceCategoryDto(
    val category: ServiceCategory,
)

data class BulkSetCategoryDto(
    // Size (1..100) is enforced explicitly in AdminController.bulkSetServiceCategory with a
    // localized message. A @field:Size here was dead (the controller param has no @Valid) and
    // misleading — a future dev could drop the manual check assuming it was live — so it was removed.
    val serviceIds: List<UUID>,
    val category: ServiceCategory,
    val onlyIfNull: Boolean = true,
)

// === Response DTOs ===

data class UncategorizedServiceDto(
    val serviceId: UUID,
    val serviceName: String,
    val masterId: UUID,
    val masterDisplayName: String,
    val createdAt: Instant,
) {
    companion object {
        fun from(s: MasterService) = UncategorizedServiceDto(
            serviceId = s.id!!,
            serviceName = s.name,
            masterId = s.master.id!!,
            masterDisplayName = s.master.displayName,
            createdAt = s.createdAt,
        )
    }
}

data class UncategorizedReportDto(
    val totalUncategorized: Long,
    val page: Int,
    val size: Int,
    val totalPages: Int,
    val services: List<UncategorizedServiceDto>,
)

data class SetCategoryResultDto(
    val service: MasterServiceDto,
    val oldCategory: ServiceCategory?,
    val newCategory: ServiceCategory,
)

data class BulkCategoryResultDto(
    val requestedCount: Int,
    val matchedCount: Int,
    val updatedCount: Int,
    val category: ServiceCategory,
)
