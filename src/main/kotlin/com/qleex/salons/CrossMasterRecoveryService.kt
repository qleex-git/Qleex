package com.qleex.salons

import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.WorkloadState
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

data class RecoverySuggestion(
    val salonMasterId: UUID,
    val salonMasterName: String,
    val salonMasterAvatarUrl: String?,
    val serviceId: UUID,
    val priceKopecks: Long,
    val durationMinutes: Int,
    val slot: SlotDto,
    val workloadState: WorkloadState,
    val reason: String,
)

data class CrossMasterRecoveryDto(
    val sameDayOptions: List<RecoverySuggestion>,
    val earliestOption: RecoverySuggestion?,
    val samePriceOptions: List<RecoverySuggestion>,
    val balancedOption: RecoverySuggestion?,
)

@Service
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class CrossMasterRecoveryService(
    private val bookingRepository: BookingRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val clock: Clock,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    companion object {
        private const val LOOKAHEAD_DAYS = 3
        private const val MAX_SUGGESTIONS_PER_BUCKET = 3
        private const val PRICE_TOLERANCE_PERCENT = 10
    }

    fun suggestAlternatives(bookingId: UUID, user: User): CrossMasterRecoveryDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Бронирование не найдено") }

        val salonMaster = booking.salonMaster
            ?: throw NotFoundException("Бронирование не найдено")
        val salon = salonMaster.salon
        if (salon.owner.id != user.id) throw NotFoundException("Бронирование не найдено")

        if (booking.status != BookingStatus.PENDING && booking.status != BookingStatus.CONFIRMED) {
            throw BusinessRuleException("Перезапись доступна только для активных бронирований")
        }

        // Get all active salon masters except current
        val otherMasters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
            .filter { it.id != salonMaster.id }

        if (otherMasters.isEmpty()) {
            return CrossMasterRecoveryDto(emptyList(), null, emptyList(), null)
        }

        val bookingDate = booking.startsAt.atZone(ZoneOffset.UTC).toLocalDate()
        val bookingPrice = booking.servicePriceSnapshotKopecks
        val today = LocalDate.now(clock)

        // Find the catalog service ID from the original booking's assignment
        val originalAssignment = salonMasterServiceRepository
            .findAllBySalonMasterIdAndIsActiveTrue(salonMaster.id!!)
            .firstOrNull { it.name().trim().lowercase() == booking.service.name.trim().lowercase() }

        val catalogServiceId = originalAssignment?.salonService?.id

        // Find matching service offerings from other masters (by catalog service ID or fallback to name+duration)
        data class MasterOffering(
            val master: com.qleex.salons.entity.SalonMaster,
            val service: com.qleex.salons.entity.SalonMasterService,
        )

        val bookingDuration = java.time.Duration.between(booking.startsAt, booking.endsAt).toMinutes().toInt()
        val bookingServiceName = booking.service.name.trim().lowercase()

        val offerings = otherMasters.flatMap { master ->
            salonMasterServiceRepository.findAllBySalonMasterIdAndIsActiveTrue(master.id!!)
                .filter { assignment ->
                    if (catalogServiceId != null) {
                        assignment.salonService.id == catalogServiceId
                    } else {
                        assignment.effectiveDurationMinutes() == bookingDuration &&
                            assignment.name().trim().lowercase() == bookingServiceName
                    }
                }
                .map { MasterOffering(master, it) }
        }

        if (offerings.isEmpty()) {
            return CrossMasterRecoveryDto(emptyList(), null, emptyList(), null)
        }

        // Collect all slots for booking date + lookahead
        val allSuggestions = mutableListOf<RecoverySuggestion>()
        val dates = (0..LOOKAHEAD_DAYS).map { bookingDate.plusDays(it.toLong()) }.filter { !it.isBefore(today) }

        for (date in dates) {
            for (offering in offerings) {
                val master = offering.master
                if (master.vacationStart != null && master.vacationEnd != null &&
                    !date.isBefore(master.vacationStart) && !date.isAfter(master.vacationEnd)
                ) continue

                val slots = try {
                    slotAvailabilityService.getAvailableSlotsForSalonMaster(master.id!!, date, offering.service.salonService.id!!)
                } catch (e: Exception) {
                    log.warn("Failed to load slots for salon master {} on {}: {}", master.id, date, e.message)
                    emptyList()
                }

                for (slot in slots) {
                    allSuggestions.add(
                        RecoverySuggestion(
                            salonMasterId = master.id!!,
                            salonMasterName = master.displayName,
                            salonMasterAvatarUrl = master.avatarUrl,
                            serviceId = offering.service.salonService.id!!,
                            priceKopecks = offering.service.effectivePriceKopecks(),
                            durationMinutes = offering.service.effectiveDurationMinutes(),
                            slot = slot,
                            workloadState = WorkloadState.BALANCED,
                            reason = "",
                        ),
                    )
                }
            }
        }

        if (allSuggestions.isEmpty()) {
            return CrossMasterRecoveryDto(emptyList(), null, emptyList(), null)
        }

        val sameDayOptions = allSuggestions
            .filter { it.slot.startsAt.atZone(ZoneOffset.UTC).toLocalDate() == bookingDate }
            .sortedBy { it.slot.startsAt }
            .take(MAX_SUGGESTIONS_PER_BUCKET)
            .map { it.copy(reason = "Сегодня") }

        val earliestOption = allSuggestions
            .minByOrNull { it.slot.startsAt }
            ?.copy(reason = "Ближайшее")

        val priceTolerance = bookingPrice * PRICE_TOLERANCE_PERCENT / 100
        val samePriceOptions = allSuggestions
            .filter { kotlin.math.abs(it.priceKopecks - bookingPrice) <= priceTolerance }
            .sortedBy { it.slot.startsAt }
            .take(MAX_SUGGESTIONS_PER_BUCKET)
            .map { it.copy(reason = "Та же цена") }

        val balancedOption = allSuggestions
            .sortedBy { it.slot.startsAt }
            .firstOrNull()
            ?.copy(reason = "Оптимальный вариант")

        return CrossMasterRecoveryDto(
            sameDayOptions = sameDayOptions,
            earliestOption = earliestOption,
            samePriceOptions = samePriceOptions,
            balancedOption = balancedOption,
        )
    }
}
