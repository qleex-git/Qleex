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

    /**
     * Create a booking through a salon.
     * Resolves the salon owner's MasterProfile + matching MasterService
     * to bridge into the standard booking creation flow.
     */
    @Transactional
    fun createSalonBooking(client: User, dto: CreateSalonBookingDto): BookingDto {
        val salon = salonRepository.findById(dto.salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        if (!salon.isActive) throw BusinessRuleException("Салон неактивен")

        val salonMaster = salonMasterRepository.findById(dto.salonMasterId)
            .orElseThrow { NotFoundException("Мастер салона не найден") }
        if (!salonMaster.isActive) throw BusinessRuleException("Мастер салона неактивен")
        if (salonMaster.salon.id != salon.id) throw NotFoundException("Мастер не принадлежит этому салону")

        // Validate service exists on this salon master
        val salonService = salonMasterServiceRepository.findById(dto.salonMasterServiceId)
            .orElseThrow { NotFoundException("Услуга не найдена") }
        if (salonService.salonMaster.id != salonMaster.id) throw NotFoundException("Услуга не найдена у этого мастера")

        // Resolve salon owner's MasterProfile (booking FK must reference master_profiles)
        val ownerProfile = masterProfileRepository.findByUserId(salon.owner.id!!)
            ?: throw BusinessRuleException("Профиль владельца салона не найден")

        // Find or create a matching MasterService on the owner's profile
        // (service with same name + duration for slot/booking compatibility)
        val ownerService = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(ownerProfile.id!!)
            .find { it.name.trim().lowercase() == salonService.name.trim().lowercase() && it.durationMinutes == salonService.durationMinutes }
            ?: throw BusinessRuleException("Услуга не настроена для записи через салон. Обратитесь к администратору салона.")

        // Delegate to standard booking creation with salonMasterId
        return bookingService.createBooking(
            client,
            CreateBookingDto(
                masterId = ownerProfile.id!!,
                serviceId = ownerService.id!!,
                startsAt = dto.startsAt,
                salonMasterId = dto.salonMasterId,
                clientRequest = dto.clientRequest,
            ),
        )
    }
}
