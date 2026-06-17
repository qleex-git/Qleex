package com.qleex.salons

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class SalonLifecycleService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
    private val clock: Clock,
) {

    companion object {
        private const val DELETION_COOLDOWN_DAYS = 30L
        private const val RESTORE_COOLDOWN_HOURS = 24L
        private val BLOCKING_STATUSES = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED)
    }

    @Transactional
    fun deactivate(user: User): SalonDto {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")
        if (!salon.isActive) throw BusinessRuleException("Салон уже приостановлен")
        if (salon.deletionRequestedAt != null) throw BusinessRuleException("Салон ожидает удаления")

        salon.isActive = false
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)

        auditService.log("SALON_DEACTIVATED", user.id, "SALON", salon.id.toString())
        return buildDto(salon)
    }

    @Transactional
    fun activate(user: User): SalonDto {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")
        if (salon.isActive) throw BusinessRuleException("Салон уже активен")
        if (salon.deletionRequestedAt != null) throw BusinessRuleException("Салон ожидает удаления, сначала отмените")
        if (salon.deletionFinalizedAt != null) throw BusinessRuleException("Салон удалён")

        salon.isActive = true
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)

        auditService.log("SALON_ACTIVATED", user.id, "SALON", salon.id.toString())
        return buildDto(salon)
    }

    @Transactional
    fun requestDeletion(user: User): SalonDto {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")

        if (salon.deletionRequestedAt != null) throw BusinessRuleException("Удаление уже запрошено")
        if (salon.deletionFinalizedAt != null) throw BusinessRuleException("Салон уже удалён")

        // Check 24h cooldown after restoration
        if (salon.deletionLastRestoredAt != null) {
            val hours = ChronoUnit.HOURS.between(salon.deletionLastRestoredAt, Instant.now(clock))
            if (hours < RESTORE_COOLDOWN_HOURS) {
                throw BusinessRuleException("Повторный запрос доступен через ${RESTORE_COOLDOWN_HOURS - hours} ч")
            }
        }

        // Block if any salon master has blocking bookings
        val now = Instant.now(clock)
        val salonMasters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        for (sm in salonMasters) {
            val bookings = bookingRepository.findBySalonMasterInRange(
                sm.id!!,
                now,
                now.plus(365, ChronoUnit.DAYS),
            ).filter { it.status in BLOCKING_STATUSES }
            if (bookings.isNotEmpty()) {
                throw BusinessRuleException("Невозможно удалить салон при наличии активных записей у мастера ${sm.displayName}")
            }
        }

        // Block if the owner's own master profile has blocking bookings.
        // existsBy* pushes the filter down to SQL — the prior load-and-filter
        // path pulled every booking for the master into the JPA session.
        val ownerProfile = masterProfileRepository.findByUserId(user.id!!)
        if (ownerProfile != null) {
            val hasBlockingOwnerBooking = bookingRepository.existsByMasterIdAndStatusInAndStartsAtAfter(
                ownerProfile.id!!, BLOCKING_STATUSES, now,
            )
            if (hasBlockingOwnerBooking) {
                throw BusinessRuleException("Невозможно удалить салон при наличии активных записей у владельца")
            }
        }

        // Track provenance: mark active salon masters as deactivated by salon
        if (ownerProfile != null && ownerProfile.isActive) {
            ownerProfile.deactivatedBySalon = true
            ownerProfile.isActive = false
            ownerProfile.updatedAt = Instant.now(clock)
            masterProfileRepository.save(ownerProfile)
        }

        salon.deletionPreviouslyActive = salon.isActive
        salon.deletionRequestedAt = Instant.now(clock)
        salon.isActive = false
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)

        auditService.log("SALON_DELETION_REQUESTED", user.id, "SALON", salon.id.toString())
        return buildDto(salon)
    }

    @Transactional
    fun restore(user: User): SalonDto {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")

        if (salon.deletionRequestedAt == null) throw BusinessRuleException("Удаление не было запрошено")
        if (salon.deletionFinalizedAt != null) throw BusinessRuleException("Салон уже удалён, восстановление невозможно")

        salon.isActive = salon.deletionPreviouslyActive ?: true
        salon.deletionRequestedAt = null
        salon.deletionPreviouslyActive = null
        salon.deletionLastRestoredAt = Instant.now(clock)
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)

        // Restore only masters that were deactivated BY this salon action (provenance)
        val ownerProfile = masterProfileRepository.findByUserId(user.id!!)
        if (ownerProfile != null && ownerProfile.deactivatedBySalon) {
            ownerProfile.isActive = true
            ownerProfile.deactivatedBySalon = false
            ownerProfile.updatedAt = Instant.now(clock)
            masterProfileRepository.save(ownerProfile)
        }

        auditService.log("SALON_DELETION_CANCELLED", user.id, "SALON", salon.id.toString())
        return buildDto(salon)
    }

    @Transactional
    fun finalizeExpiredDeletions() {
        val cutoff = Instant.now(clock).minus(DELETION_COOLDOWN_DAYS, ChronoUnit.DAYS)
        val salons = salonRepository.findAllByDeletionRequestedAtBeforeAndDeletionFinalizedAtIsNull(cutoff)

        for (salon in salons) {
            // Anonymize — wipe the full location identity too, not just name.
            // Leaving address / geo / FIAS / KLADR would let a deleted salon's
            // exact location be reconstructed (FIAS/KLADR resolve to a canonical
            // address via public registries) — a 152-ФЗ retention gap. Mirrors
            // the master-profile PII wipe.
            salon.name = "Удалённый салон"
            salon.logoUrl = null
            salon.description = null
            salon.address = null
            salon.city = null
            salon.latitude = null
            salon.longitude = null
            salon.fiasId = null
            salon.kladrId = null
            salon.isActive = false
            salon.deletionFinalizedAt = Instant.now(clock)
            salon.updatedAt = Instant.now(clock)
            salonRepository.save(salon)

            // Deactivate and anonymize ALL salon masters (including already-inactive)
            val masters = salonMasterRepository.findAllBySalonId(salon.id!!)
            for (sm in masters) {
                sm.isActive = false
                sm.updatedAt = Instant.now(clock)
                salonMasterRepository.save(sm)
            }

            auditService.log("SALON_DELETION_FINALIZED", salon.owner.id, "SALON", salon.id.toString())
        }
    }

    private fun buildDto(salon: com.qleex.salons.entity.Salon): SalonDto {
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }
}
