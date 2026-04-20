package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.AssignSalonServiceDto
import com.qleex.salons.dto.CreateSalonMasterDto
import com.qleex.salons.dto.SalonMasterDto
import com.qleex.salons.dto.SalonMasterScheduleDto
import com.qleex.salons.dto.SalonMasterServiceDto
import com.qleex.salons.dto.UpdateSalonMasterDto
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.entity.SalonMasterService
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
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
class SalonMasterService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val scheduleRepository: SalonMasterScheduleRepository,
    private val serviceRepository: SalonMasterServiceRepository,
    private val salonServiceRepository: SalonServiceRepository,
    private val clock: Clock,
) {
    companion object {
        const val MAX_MASTERS_PER_SALON = 20
    }

    fun listMasters(salonId: UUID): List<SalonMasterDto> {
        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)
        if (masters.isEmpty()) return emptyList()

        val masterIds = masters.map { it.id!! }
        val allSchedules = scheduleRepository.findAllBySalonMasterIdIn(masterIds).groupBy { it.salonMaster.id }
        val allServices = serviceRepository.findAllBySalonMasterIdInAndIsActiveTrue(masterIds).groupBy { it.salonMaster.id }

        return masters.map { master ->
            SalonMasterDto.from(
                master,
                allSchedules[master.id] ?: emptyList(),
                allServices[master.id] ?: emptyList(),
            )
        }
    }

    @Transactional
    fun createMaster(owner: User, dto: CreateSalonMasterDto): SalonMasterDto {
        val salon = getOwnedSalon(owner)
        val count = salonMasterRepository.countBySalonId(salon.id!!)
        if (count >= MAX_MASTERS_PER_SALON) {
            throw BusinessRuleException("Максимум $MAX_MASTERS_PER_SALON мастеров в салоне")
        }
        val master = salonMasterRepository.save(
            SalonMaster(
                salon = salon,
                displayName = dto.displayName,
                avatarUrl = dto.avatarUrl,
                bio = dto.bio,
                sortOrder = count,
            )
        )
        return SalonMasterDto.from(master, emptyList(), emptyList())
    }

    @Transactional
    fun updateMaster(owner: User, masterId: UUID, dto: UpdateSalonMasterDto): SalonMasterDto {
        val master = getOwnedMaster(owner, masterId)
        dto.displayName?.let { master.displayName = it }
        dto.avatarUrl?.let { master.avatarUrl = it }
        dto.bio?.let { master.bio = it }
        master.updatedAt = Instant.now(clock)
        val schedules = scheduleRepository.findAllBySalonMasterId(master.id!!)
        val services = serviceRepository.findAllBySalonMasterIdAndIsActiveTrue(master.id!!)
        return SalonMasterDto.from(master, schedules, services)
    }

    @Transactional
    fun deactivateMaster(owner: User, masterId: UUID) {
        val master = getOwnedMaster(owner, masterId)
        master.isActive = false
        master.updatedAt = Instant.now(clock)
        salonMasterRepository.save(master)
    }

    @Transactional
    fun replaceSchedule(owner: User, masterId: UUID, slots: List<SalonMasterScheduleDto>): List<SalonMasterScheduleDto> {
        val master = getOwnedMaster(owner, masterId)
        slots.forEach { slot ->
            if (!slot.endTime.isAfter(slot.startTime)) {
                throw BusinessRuleException("Время окончания должно быть позже начала (${slot.dayOfWeek})")
            }
        }
        scheduleRepository.deleteAllBySalonMasterId(master.id!!)
        val saved = slots.map { slot ->
            scheduleRepository.save(
                SalonMasterSchedule(
                    salonMaster = master,
                    dayOfWeek = slot.dayOfWeek,
                    startTime = slot.startTime,
                    endTime = slot.endTime,
                )
            )
        }
        return saved.map { SalonMasterScheduleDto.from(it) }
    }

    @Transactional
    fun replaceServices(owner: User, masterId: UUID, assignments: List<AssignSalonServiceDto>): List<SalonMasterServiceDto> {
        val master = getOwnedMaster(owner, masterId)
        val salon = master.salon

        // Validate all referenced catalog services exist and belong to this salon
        val catalogServices = assignments.map { dto ->
            val svc = salonServiceRepository.findById(dto.salonServiceId)
                .orElseThrow { BusinessRuleException("Услуга каталога не найдена: ${dto.salonServiceId}") }
            if (svc.salon.id != salon.id) throw BusinessRuleException("Услуга не принадлежит этому салону")
            if (!svc.isActive) throw BusinessRuleException("Услуга «${svc.name}» деактивирована")
            dto to svc
        }

        // Deactivate old assignments
        val existing = serviceRepository.findAllBySalonMasterIdAndIsActiveTrue(master.id!!)
        existing.forEach { it.isActive = false; it.updatedAt = Instant.now(clock) }

        // Create new assignments
        val saved = catalogServices.mapIndexed { idx, (dto, catalogSvc) ->
            serviceRepository.save(
                SalonMasterService(
                    salonMaster = master,
                    salonService = catalogSvc,
                    priceKopecksOverride = dto.priceOverride?.let { it.toLong() * 100L },
                    durationMinutesOverride = dto.durationOverride,
                    sortOrder = idx,
                )
            )
        }
        return saved.map { SalonMasterServiceDto.from(it) }
    }

    fun listPublicMasters(salonId: UUID): List<SalonMasterDto> {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        if (!salon.isActive) throw NotFoundException("Салон не найден")
        return listMasters(salonId)
    }

    private fun getOwnedSalon(owner: User): com.qleex.salons.entity.Salon {
        return salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
    }

    private fun getOwnedMaster(owner: User, masterId: UUID): SalonMaster {
        val salon = getOwnedSalon(owner)
        val master = salonMasterRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер салона не найден") }
        if (master.salon.id != salon.id) {
            throw NotFoundException("Мастер салона не найден")
        }
        return master
    }
}
