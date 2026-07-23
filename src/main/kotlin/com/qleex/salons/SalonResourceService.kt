package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.CreateSalonResourceDto
import com.qleex.salons.dto.SalonResourceDto
import com.qleex.salons.dto.UpdateSalonResourceDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonResource
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonResourceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class SalonResourceService(
    private val salonRepository: SalonRepository,
    private val resourceRepository: SalonResourceRepository,
    private val clock: Clock,
) {
    companion object {
        const val MAX_RESOURCES_PER_SALON = 50
    }

    /** Owner-facing list — includes inactive so the owner can reactivate. */
    fun listResources(owner: User): List<SalonResourceDto> {
        val salon = getOwnedSalon(owner)
        return resourceRepository.findAllBySalonIdOrderBySortOrder(salon.id!!).map { SalonResourceDto.from(it) }
    }

    @Transactional
    fun createResource(owner: User, dto: CreateSalonResourceDto): SalonResourceDto {
        val salon = getOwnedSalon(owner)
        val count = resourceRepository.countBySalonIdAndIsActiveTrue(salon.id!!)
        if (count >= MAX_RESOURCES_PER_SALON) {
            throw BusinessRuleException("Максимум $MAX_RESOURCES_PER_SALON ресурсов в салоне")
        }
        val resource = resourceRepository.save(
            SalonResource(
                salon = salon,
                name = dto.name.trim(),
                kind = dto.kind,
                sortOrder = count,
            ),
        )
        return SalonResourceDto.from(resource)
    }

    @Transactional
    fun updateResource(owner: User, resourceId: UUID, dto: UpdateSalonResourceDto): SalonResourceDto {
        val resource = getOwnedResource(owner, resourceId)
        dto.name?.let { resource.name = it.trim() }
        dto.kind?.let { resource.kind = it }
        dto.active?.let { resource.isActive = it }
        resource.updatedAt = Instant.now(clock)
        return SalonResourceDto.from(resourceRepository.save(resource))
    }

    @Transactional
    fun deactivateResource(owner: User, resourceId: UUID) {
        val resource = getOwnedResource(owner, resourceId)
        // Soft-delete only: existing bookings keep their salon_resource_id and the
        // FK stays valid. A hard delete would orphan booking history and could trip
        // the FK if any booking still references the row.
        resource.isActive = false
        resource.updatedAt = Instant.now(clock)
        resourceRepository.save(resource)
    }

    private fun getOwnedSalon(owner: User): Salon =
        salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")

    private fun getOwnedResource(owner: User, resourceId: UUID): SalonResource {
        val salon = getOwnedSalon(owner)
        val resource = resourceRepository.findById(resourceId)
            .orElseThrow { NotFoundException("Ресурс не найден") }
        if (resource.salon.id != salon.id) {
            throw NotFoundException("Ресурс не найден")
        }
        return resource
    }
}
