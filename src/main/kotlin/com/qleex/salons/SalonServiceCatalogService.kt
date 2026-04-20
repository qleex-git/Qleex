package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.CreateSalonServiceDto
import com.qleex.salons.dto.SalonServiceDto
import com.qleex.salons.dto.UpdateSalonServiceDto
import com.qleex.salons.entity.SalonService
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class SalonServiceCatalogService(
    private val salonRepository: SalonRepository,
    private val salonServiceRepository: SalonServiceRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val clock: Clock,
) {

    companion object {
        const val MAX_SERVICES_PER_SALON = 50
    }

    fun listServices(owner: User): List<SalonServiceDto> {
        val salon = getOwnedSalon(owner)
        return salonServiceRepository.findAllBySalonIdOrderBySortOrder(salon.id!!)
            .map { SalonServiceDto.from(it) }
    }

    fun listActiveServices(salonId: UUID): List<SalonServiceDto> =
        salonServiceRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)
            .map { SalonServiceDto.from(it) }

    @Transactional
    fun createService(owner: User, dto: CreateSalonServiceDto): SalonServiceDto {
        val salon = getOwnedSalon(owner)
        val count = salonServiceRepository.countBySalonIdAndIsActiveTrue(salon.id!!)
        if (count >= MAX_SERVICES_PER_SALON) {
            throw BusinessRuleException("Максимум $MAX_SERVICES_PER_SALON услуг в каталоге салона")
        }
        val service = salonServiceRepository.save(
            SalonService(
                salon = salon,
                name = dto.title.trim(),
                priceKopecks = dto.price.toLong() * 100L,
                durationMinutes = dto.durationMinutes,
                category = dto.category,
                description = dto.description?.trim(),
                autoConfirm = dto.autoConfirm,
                aftercareText = dto.aftercareText?.trim(),
                sortOrder = count,
            )
        )
        return SalonServiceDto.from(service)
    }

    @Transactional
    fun updateService(owner: User, serviceId: UUID, dto: UpdateSalonServiceDto): SalonServiceDto {
        val service = getOwnedService(owner, serviceId)
        dto.title?.let { service.name = it.trim() }
        dto.price?.let { service.priceKopecks = it.toLong() * 100L }
        dto.durationMinutes?.let { service.durationMinutes = it }
        dto.category?.let { service.category = it }
        dto.description?.let { service.description = it.trim() }
        dto.autoConfirm?.let { service.autoConfirm = it }
        dto.aftercareText?.let { service.aftercareText = it.trim() }
        dto.sortOrder?.let { service.sortOrder = it }
        service.updatedAt = Instant.now(clock)
        return SalonServiceDto.from(service)
    }

    @Transactional
    fun deleteService(owner: User, serviceId: UUID) {
        val service = getOwnedService(owner, serviceId)
        if (salonMasterServiceRepository.existsBySalonServiceIdAndIsActiveTrue(serviceId)) {
            throw BusinessRuleException("Сначала уберите услугу у всех мастеров")
        }
        service.isActive = false
        service.updatedAt = Instant.now(clock)
    }

    private fun getOwnedSalon(owner: User) =
        salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")

    private fun getOwnedService(owner: User, serviceId: UUID): SalonService {
        val salon = getOwnedSalon(owner)
        val service = salonServiceRepository.findById(serviceId)
            .orElseThrow { NotFoundException("Услуга не найдена") }
        if (service.salon.id != salon.id) throw NotFoundException("Услуга не найдена")
        return service
    }
}
