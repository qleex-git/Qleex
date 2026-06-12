package com.qleex.salons

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.salons.dto.CreateSalonBookingDto
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class SalonBookingService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val bookingService: BookingService,
) {

    @Transactional
    fun createSalonBooking(client: User, dto: CreateSalonBookingDto): BookingDto {
        val salon = salonRepository.findById(dto.salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        if (!salon.isActive) throw BusinessRuleException("Салон неактивен")

        val salonMaster = salonMasterRepository.findById(dto.salonMasterId)
            .orElseThrow { NotFoundException("Мастер салона не найден") }
        if (!salonMaster.isActive) throw BusinessRuleException("Мастер салона неактивен")
        if (salonMaster.salon.id != salon.id) throw NotFoundException("Мастер не принадлежит этому салону")

        // Find the assignment: this master + this catalog service
        val assignment = salonMasterServiceRepository
            .findBySalonMasterIdAndSalonServiceId(dto.salonMasterId, dto.salonServiceId)
            ?: throw NotFoundException("Услуга не найдена у этого мастера")
        if (!assignment.isActive) throw BusinessRuleException("Услуга деактивирована у этого мастера")

        // Resolve salon owner's MasterProfile (booking FK must reference master_profiles)
        val ownerProfile = masterProfileRepository.findByUserId(salon.owner.id!!)
            ?: throw BusinessRuleException("Профиль владельца салона не найден")

        // Prefer FK (set at assignment time by SalonMasterService.replaceServices);
        // fall back to name+duration fuzzy match for legacy rows that predate V46.
        // Phase 12 audit-2026-05-09: eliminates per-booking fuzzy scan in the hot path.
        val catalogService = assignment.salonService
        val ownerService = assignment.masterService
            ?: run {
                val serviceName = catalogService.name.trim().lowercase()
                val catalogDuration = catalogService.durationMinutes
                masterServiceRepository.findAllByMasterIdAndIsActiveTrue(ownerProfile.id!!)
                    .find { it.name.trim().lowercase() == serviceName && it.durationMinutes == catalogDuration }
            }
            ?: throw BusinessRuleException("Услуга не настроена для записи через салон. Обратитесь к администратору салона.")

        return bookingService.createBooking(
            client,
            CreateBookingDto(
                masterId = ownerProfile.id!!,
                serviceId = ownerService.id!!,
                startsAt = dto.startsAt,
                salonMasterId = dto.salonMasterId,
                clientRequest = dto.clientRequest,
                source = com.qleex.bookings.enums.BookingSource.SALON,
            ),
        )
    }
}
