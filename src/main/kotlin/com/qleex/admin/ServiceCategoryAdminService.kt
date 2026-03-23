package com.qleex.admin

import com.qleex.admin.dto.BulkCategoryResultDto
import com.qleex.admin.dto.SetCategoryResultDto
import com.qleex.admin.dto.UncategorizedReportDto
import com.qleex.admin.dto.UncategorizedServiceDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.cache.annotation.CacheEvict
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class ServiceCategoryAdminService(
    private val masterServiceRepository: MasterServiceRepository,
    private val adminAuditService: AdminAuditService,
) {

    fun listUncategorized(page: Int, size: Int): UncategorizedReportDto {
        val cappedSize = size.coerceAtMost(100)
        val pageable = PageRequest.of(page, cappedSize)
        val servicesPage = masterServiceRepository.findUncategorizedActive(pageable)
        val totalUncategorized = masterServiceRepository.countUncategorizedActive()
        return UncategorizedReportDto(
            totalUncategorized = totalUncategorized,
            page = page,
            size = cappedSize,
            totalPages = servicesPage.totalPages,
            services = servicesPage.content.map { UncategorizedServiceDto.from(it) },
        )
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun setCategory(
        serviceId: UUID,
        category: ServiceCategory,
        actor: User,
        request: HttpServletRequest,
    ): SetCategoryResultDto {
        val service = masterServiceRepository.findById(serviceId)
            .orElseThrow { NotFoundException("Service not found") }
        val oldCategory = service.category
        service.category = category
        masterServiceRepository.save(service)

        adminAuditService.logWriteActionWithDetails(
            action = "SET_SERVICE_CATEGORY",
            actor = actor,
            request = request,
            entityType = "MASTER_SERVICE",
            entityId = serviceId.toString(),
            details = mapOf(
                "serviceId" to serviceId.toString(),
                "serviceName" to service.name,
                "masterId" to service.master.id.toString(),
                "masterDisplayName" to service.master.displayName,
                "oldCategory" to oldCategory?.name,
                "newCategory" to category.name,
                "isOverwrite" to (oldCategory != null),
            ),
        )

        return SetCategoryResultDto(
            service = MasterServiceDto.from(service),
            oldCategory = oldCategory,
            newCategory = category,
        )
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun bulkSetCategory(
        serviceIds: List<UUID>,
        category: ServiceCategory,
        onlyIfNull: Boolean,
        actor: User,
        request: HttpServletRequest,
    ): BulkCategoryResultDto {
        val uniqueIds = serviceIds.distinct()
        val found = masterServiceRepository.findAllById(uniqueIds)
        val eligible = if (onlyIfNull) found.filter { it.category == null } else found

        eligible.forEach { it.category = category }
        masterServiceRepository.saveAll(eligible)

        adminAuditService.logWriteActionWithDetails(
            action = "BULK_SET_SERVICE_CATEGORY",
            actor = actor,
            request = request,
            entityType = "MASTER_SERVICE",
            entityId = "bulk",
            details = mapOf(
                "category" to category.name,
                "requestedCount" to uniqueIds.size,
                "matchedCount" to found.size,
                "updatedCount" to eligible.size,
                "onlyIfNull" to onlyIfNull,
                "serviceIds" to eligible.map { it.id.toString() },
            ),
        )

        return BulkCategoryResultDto(
            requestedCount = uniqueIds.size,
            matchedCount = found.size,
            updatedCount = eligible.size,
            category = category,
        )
    }
}
