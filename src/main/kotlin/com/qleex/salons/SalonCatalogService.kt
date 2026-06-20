package com.qleex.salons

import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.SlotScoring
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.SalonAnySlotDto
import com.qleex.salons.dto.SalonCatalogServiceDto
import com.qleex.salons.dto.SalonServiceOfferingDto
import com.qleex.salons.dto.SlotSortMode
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonServiceRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

@Service
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class SalonCatalogService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val salonServiceRepository: SalonServiceRepository,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val clock: Clock,
) {

    fun getServiceCatalog(salonId: UUID): List<SalonCatalogServiceDto> {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }

        val catalogServices = salonServiceRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        if (catalogServices.isEmpty()) return emptyList()

        // Count how many active masters offer each catalog service
        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        val masterIds = masters.map { it.id!! }
        val assignments = if (masterIds.isNotEmpty()) {
            salonMasterServiceRepository.findAllBySalonMasterIdInAndIsActiveTrue(masterIds)
        } else {
            emptyList()
        }

        val assignmentsByCatalogId = assignments.groupBy { it.salonService.id!! }

        return catalogServices.map { svc ->
            val assigned = assignmentsByCatalogId[svc.id!!] ?: emptyList()
            val prices = if (assigned.isNotEmpty()) assigned.map { it.effectivePriceKopecks() } else listOf(svc.priceKopecks)
            val durations = if (assigned.isNotEmpty()) assigned.map { it.effectiveDurationMinutes() } else listOf(svc.durationMinutes)

            SalonCatalogServiceDto(
                id = svc.id!!,
                key = svc.name.trim().lowercase(),
                name = svc.name,
                minPriceKopecks = prices.min(),
                maxPriceKopecks = prices.max(),
                minDurationMinutes = durations.min(),
                maxDurationMinutes = durations.max(),
                masterCount = assigned.map { it.salonMaster.id }.distinct().size,
            )
        }
    }

    fun getServiceMasters(salonId: UUID, serviceId: UUID): List<SalonServiceOfferingDto> {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }

        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        val today = LocalDate.now(clock)

        val masterIds = masters.map { it.id!! }
        val assignments = if (masterIds.isNotEmpty()) {
            salonMasterServiceRepository.findAllBySalonMasterIdInAndIsActiveTrue(masterIds)
        } else {
            emptyList()
        }

        return masters.flatMap { master ->
            assignments
                .filter { it.salonMaster.id == master.id && it.salonService.id == serviceId }
                .map { assignment ->
                    val onVacation = master.vacationStart != null && master.vacationEnd != null &&
                        !today.isBefore(master.vacationStart) && !today.isAfter(master.vacationEnd)
                    SalonServiceOfferingDto(
                        salonMasterId = master.id!!,
                        salonMasterName = master.displayName,
                        salonMasterAvatarUrl = master.avatarUrl,
                        serviceId = assignment.salonService.id!!,
                        priceKopecks = assignment.effectivePriceKopecks(),
                        durationMinutes = assignment.effectiveDurationMinutes(),
                        onVacation = onVacation,
                    )
                }
        }
    }

    fun getAnyMasterSlots(salonId: UUID, date: LocalDate, serviceId: UUID, sortMode: SlotSortMode = SlotSortMode.EARLIEST): List<SalonAnySlotDto> {
        val offerings = getServiceMasters(salonId, serviceId)
            .filter { !it.onVacation }

        if (offerings.isEmpty()) return emptyList()

        val now = java.time.Instant.now(clock)
        val allSlots = offerings.flatMap { offering ->
            val slots = slotAvailabilityService.getAvailableSlotsForSalonMaster(
                offering.salonMasterId, date, offering.serviceId,
            )
            slots.map { slot ->
                SalonAnySlotDto(
                    startsAt = slot.startsAt,
                    endsAt = slot.endsAt,
                    salonMasterId = offering.salonMasterId,
                    salonMasterName = offering.salonMasterName,
                    priceKopecks = offering.priceKopecks,
                    durationMinutes = offering.durationMinutes,
                    // A4 surfaces a per-slot RECOMMENDED *label* only; the sort order
                    // below is still earliest-first (score-based ranking via
                    // computeFinalScore is intentionally deferred).
                    reason = if (sortMode == SlotSortMode.RECOMMENDED) {
                        val minutesFromNow = java.time.temporal.ChronoUnit.MINUTES.between(now, slot.startsAt).coerceAtLeast(0)
                        // Real per-slot gap score from the engine (was a hardcoded 50);
                        // fall back to the engine's no-context default (100) if absent.
                        SlotScoring.determineReason(minutesFromNow, slot.gapScore ?: 100, null)
                    } else {
                        null
                    },
                )
            }
        }

        return when (sortMode) {
            SlotSortMode.EARLIEST -> allSlots.sortedWith(compareBy({ it.startsAt }, { it.priceKopecks }, { it.salonMasterName }))
            SlotSortMode.CHEAPEST -> allSlots.sortedWith(compareBy({ it.priceKopecks }, { it.startsAt }, { it.salonMasterName }))
            SlotSortMode.RECOMMENDED -> allSlots.sortedWith(compareBy({ it.startsAt }, { it.priceKopecks }, { it.salonMasterName }))
        }
    }
}
