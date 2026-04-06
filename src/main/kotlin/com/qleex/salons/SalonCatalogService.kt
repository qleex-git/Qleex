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
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

@Service
class SalonCatalogService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val clock: Clock,
) {

    fun getServiceCatalog(salonId: UUID): List<SalonCatalogServiceDto> {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }

        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        if (masters.isEmpty()) return emptyList()

        val masterIds = masters.map { it.id!! }
        val servicesByMasterId = salonMasterServiceRepository
            .findAllBySalonMasterIdInAndIsActiveTrue(masterIds)
            .groupBy { it.salonMaster.id!! }

        val allServices = masters.flatMap { master ->
            (servicesByMasterId[master.id!!] ?: emptyList()).map { master to it }
        }

        return allServices
            .groupBy { (_, svc) -> svc.name.trim().lowercase() }
            .map { (key, items) ->
                val prices = items.map { it.second.priceKopecks }
                val durations = items.map { it.second.durationMinutes }
                val masterIds = items.map { it.first.id }.distinct()
                val displayName = items.first().second.name.trim()

                SalonCatalogServiceDto(
                    key = key,
                    name = displayName,
                    minPriceKopecks = prices.min(),
                    maxPriceKopecks = prices.max(),
                    minDurationMinutes = durations.min(),
                    maxDurationMinutes = durations.max(),
                    masterCount = masterIds.size,
                )
            }
            .sortedByDescending { it.masterCount }
    }

    fun getServiceMasters(salonId: UUID, serviceKey: String): List<SalonServiceOfferingDto> {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }

        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        val today = LocalDate.now(clock)

        val masterIds = masters.map { it.id!! }
        val servicesByMasterId = salonMasterServiceRepository
            .findAllBySalonMasterIdInAndIsActiveTrue(masterIds)
            .groupBy { it.salonMaster.id!! }

        return masters.flatMap { master ->
            (servicesByMasterId[master.id!!] ?: emptyList())
                .filter { it.name.trim().lowercase() == serviceKey }
                .map { svc ->
                    val onVacation = master.vacationStart != null && master.vacationEnd != null &&
                        !today.isBefore(master.vacationStart) && !today.isAfter(master.vacationEnd)
                    SalonServiceOfferingDto(
                        salonMasterId = master.id!!,
                        salonMasterName = master.displayName,
                        salonMasterAvatarUrl = master.avatarUrl,
                        serviceId = svc.id!!,
                        priceKopecks = svc.priceKopecks,
                        durationMinutes = svc.durationMinutes,
                        onVacation = onVacation,
                    )
                }
        }
    }

    fun getAnyMasterSlots(salonId: UUID, date: LocalDate, serviceKey: String, sortMode: SlotSortMode = SlotSortMode.EARLIEST): List<SalonAnySlotDto> {
        val offerings = getServiceMasters(salonId, serviceKey)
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
                    reason = if (sortMode == SlotSortMode.RECOMMENDED) {
                        val minutesFromNow = java.time.temporal.ChronoUnit.MINUTES.between(now, slot.startsAt).coerceAtLeast(0)
                        SlotScoring.determineReason(minutesFromNow, 50, null) // simplified — full scoring later
                    } else null,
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
