package com.qleex.masters

import com.qleex.bookings.SystemCancelReasons
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.CreateServiceVariantDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.dto.ServiceVariantDto
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.ServiceVariant
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.users.entity.User
import org.springframework.cache.annotation.CacheEvict
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * CRUD for master services (offerings) and service variants.
 *
 * Delegates completeness recalculation back to [MasterProfileService].
 */
@Service
class MasterServiceCrudService(
    private val masterServiceRepository: MasterServiceRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val bookingRepository: BookingRepository,
    private val recurringBookingService: RecurringBookingService,
    @Lazy private val systemCancellationService: com.qleex.bookings.SystemBookingCancellationService,
    private val masterProfileService: MasterProfileService,
    private val clock: Clock,
) {

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun addService(user: User, dto: CreateMasterServiceDto): MasterServiceDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val nextSortOrder = masterServiceRepository.findMaxSortOrderByMasterId(profile.id!!) + 1
        val service = masterServiceRepository.save(
            MasterService(
                master = profile,
                name = dto.title,
                priceKopecks = dto.price * 100L,
                durationMinutes = dto.durationMinutes,
                category = dto.category,
                description = com.qleex.common.TextNormalizer.normalizeOrNull(dto.description, 500),
                sortOrder = nextSortOrder,
                autoConfirm = dto.autoConfirm,
                aftercareText = com.qleex.common.TextNormalizer.normalizeOrNull(dto.aftercareText, 1000),
                rebookIntervalDays = dto.rebookIntervalDays,
            )
        )
        masterProfileService.updateCompletenessFor(profile)
        return MasterServiceDto.from(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun updateService(user: User, serviceId: UUID, dto: CreateMasterServiceDto): MasterServiceDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")
        service.name = dto.title
        service.priceKopecks = dto.price * 100L
        service.durationMinutes = dto.durationMinutes
        service.category = dto.category
        service.description = com.qleex.common.TextNormalizer.normalizeOrNull(dto.description, 500)
        service.autoConfirm = dto.autoConfirm
        service.aftercareText = com.qleex.common.TextNormalizer.normalizeOrNull(dto.aftercareText, 1000)
        service.rebookIntervalDays = dto.rebookIntervalDays
        masterServiceRepository.save(service)
        masterProfileService.updateCompletenessFor(profile)
        return MasterServiceDto.from(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun reorderServices(user: User, dto: com.qleex.masters.dto.ReorderServicesDto): List<MasterServiceDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val services = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(profile.id!!)
            .associateBy { it.id!! }

        if (dto.serviceIds.toSet().size != dto.serviceIds.size) {
            throw BusinessRuleException("Дублирующиеся ID услуг в запросе сортировки")
        }
        // Require the COMPLETE active-service set. A partial list would reindex
        // the supplied subset to 0..n-1 while the omitted services keep their old
        // sortOrder → colliding/duplicate sort_order (there is no DB uniqueness on
        // it). Sibling of the reorderPortfolio guard (484857a4).
        if (dto.serviceIds.size != services.size) {
            throw BusinessRuleException("Передайте полный список услуг для сортировки")
        }
        dto.serviceIds.forEach { id ->
            if (id !in services) throw NotFoundException("Услуга $id не найдена")
        }

        dto.serviceIds.forEachIndexed { index, id ->
            services[id]!!.sortOrder = index
        }
        masterServiceRepository.saveAll(services.values)
        return services.values
            .sortedWith(compareBy({ it.sortOrder }, { it.name }))
            .map { MasterServiceDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun deleteService(user: User, serviceId: UUID, force: Boolean = false) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")

        // Check future bookings
        val futureBookings = bookingRepository.findFutureByServiceId(
            serviceId, listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED), Instant.now(clock)
        )
        if (futureBookings.isNotEmpty() && !force) {
            throw BusinessRuleException("Невозможно скрыть услугу: есть ${futureBookings.size} предстоящих записей. Используйте force=true для отмены")
        }
        if (futureBookings.isNotEmpty()) {
            systemCancellationService.cancelBookings(futureBookings, SystemCancelReasons.SERVICE_DELETED)
        }

        service.isActive = false
        masterServiceRepository.save(service)
        serviceVariantRepository.deactivateAllByServiceId(service.id!!)
        masterPortfolioPhotoRepository.unlinkByServiceId(service.id!!)
        recurringBookingService.cancelSeriesForService(service.id!!)
        masterProfileService.updateCompletenessFor(profile)
    }

    // ── Service Variants ──────────────────────────────────────────────────────

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun createVariant(user: User, serviceId: UUID, dto: CreateServiceVariantDto): ServiceVariantDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")
        if (!service.isActive) throw BusinessRuleException("Услуга неактивна")
        if (serviceVariantRepository.countByServiceIdAndIsActiveTrue(service.id!!) >= 10)
            throw BusinessRuleException("Максимум 10 вариантов на услугу")
        val name = dto.name.trim()
        val sortOrder = serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(service.id!!).size
        val variant = try {
            serviceVariantRepository.save(
                ServiceVariant(
                    service = service, name = name, priceKopecks = dto.price * 100L,
                    durationMinutes = dto.durationMinutes, sortOrder = sortOrder,
                )
            )
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            throw BusinessRuleException("Вариант с таким названием уже существует")
        }
        return ServiceVariantDto.from(variant)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun updateVariant(user: User, serviceId: UUID, variantId: UUID, dto: CreateServiceVariantDto): ServiceVariantDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")
        val variant = serviceVariantRepository.findByIdAndServiceId(variantId, service.id!!)
            ?: throw NotFoundException("Вариант не найден")
        variant.name = dto.name.trim()
        variant.priceKopecks = dto.price * 100L
        variant.durationMinutes = dto.durationMinutes
        try {
            serviceVariantRepository.save(variant)
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            throw BusinessRuleException("Вариант с таким названием уже существует")
        }
        return ServiceVariantDto.from(variant)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun deleteVariant(user: User, serviceId: UUID, variantId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")
        val variant = serviceVariantRepository.findByIdAndServiceId(variantId, service.id!!)
            ?: throw NotFoundException("Вариант не найден")
        variant.isActive = false
        serviceVariantRepository.save(variant)
    }
}
