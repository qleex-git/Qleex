package com.qleex.salons

import com.qleex.bookings.BookingConstraintHelper
import com.qleex.bookings.BookingReadEnrichmentService
import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.salons.dto.CreateSalonBookingDto
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonResourceRepository
import com.qleex.users.entity.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class SalonBookingService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val salonResourceRepository: SalonResourceRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val bookingRepository: BookingRepository,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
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

    /**
     * Assign, reassign or clear ([salonResourceId] = null) the room/chair/equipment a booking
     * occupies. Owner-only, and both the booking and the resource must belong to the caller's
     * salon. The DB guard `no_resource_double_booking` is the authority: if the resource already
     * holds an overlapping booking, the flush trips it and we surface a friendly 409.
     */
    @Transactional
    fun setBookingResource(owner: User, bookingId: UUID, salonResourceId: UUID?): BookingDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")

        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        // A salon booking sits on the owner's own MasterProfile — so the booking's master.user
        // is the owner. This gate keeps one owner from touching another salon's bookings.
        if (booking.master.user.id != owner.id) {
            throw NotFoundException("Запись не найдена")
        }
        // Only an active booking may (re)hold a resource — attaching to a COMPLETED/NO_SHOW booking
        // would reserve the room for a past interval in the no_resource_double_booking guard, and
        // attaching to a CANCELLED one is a silent no-op (excluded from the guard). Same lifecycle
        // gate the rest of the booking mutations use.
        if (booking.status !in listOf(com.qleex.bookings.enums.BookingStatus.PENDING, com.qleex.bookings.enums.BookingStatus.CONFIRMED)) {
            throw BusinessRuleException("Ресурс можно менять только у активных записей")
        }

        booking.salonResource = if (salonResourceId != null) {
            val resource = salonResourceRepository.findById(salonResourceId)
                .orElseThrow { NotFoundException("Ресурс не найден") }
            if (resource.salon.id != salon.id) throw NotFoundException("Ресурс не найден")
            if (!resource.isActive) throw BusinessRuleException("Ресурс неактивен")
            resource
        } else {
            null
        }

        try {
            bookingRepository.saveAndFlush(booking)
        } catch (ex: DataIntegrityViolationException) {
            if (BookingConstraintHelper.isResourceOverlapViolation(ex)) {
                throw BusinessRuleException("Ресурс занят в это время")
            }
            throw ex
        }
        return bookingReadEnrichmentService.assembleDto(booking)
    }
}
