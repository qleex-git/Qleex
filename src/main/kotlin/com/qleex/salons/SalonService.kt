package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.dto.CreateSalonDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.UpdateSalonDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class SalonService(
    private val salonRepository: SalonRepository,
    private val masterProfileRepository: MasterProfileRepository,
) {

    fun getSalon(salonId: UUID): SalonDto {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val count = masterProfileRepository.countBySalonId(salonId)
        return SalonDto.from(salon, count)
    }

    fun getMySalon(owner: User): SalonDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }

    @Transactional
    fun createSalon(owner: User, dto: CreateSalonDto): SalonDto {
        if (salonRepository.findByOwnerId(owner.id!!) != null) {
            throw BusinessRuleException("Салон уже существует для этого пользователя")
        }
        val salon = salonRepository.save(
            Salon(
                name = dto.name,
                owner = owner,
                logoUrl = dto.logoUrl,
                primaryColor = dto.primaryColor ?: "#000000",
                description = dto.description,
            )
        )
        return SalonDto.from(salon, 0)
    }

    @Transactional
    fun updateSalon(owner: User, dto: UpdateSalonDto): SalonDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        dto.name?.let { salon.name = it }
        dto.logoUrl?.let { salon.logoUrl = it }
        dto.primaryColor?.let { salon.primaryColor = it }
        dto.description?.let { salon.description = it }
        salon.updatedAt = Instant.now()
        salonRepository.save(salon)
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }

    @Transactional
    fun inviteMaster(owner: User, masterUserId: UUID) {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        val profile = masterProfileRepository.findByUserId(masterUserId)
            ?: throw NotFoundException("Профиль мастера не найден")
        if (profile.salon != null) {
            throw BusinessRuleException("Мастер уже принадлежит салону")
        }
        profile.salon = salon
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
    }

    @Transactional
    fun removeMaster(owner: User, masterUserId: UUID) {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        val profile = masterProfileRepository.findByUserId(masterUserId)
            ?: throw NotFoundException("Профиль мастера не найден")
        if (profile.salon?.id != salon.id) {
            throw BusinessRuleException("Мастер не принадлежит этому салону")
        }
        profile.salon = null
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
    }

    fun resolveOwnerTimezone(owner: User): String {
        val profile = masterProfileRepository.findByUserId(owner.id!!)
        val tz = profile?.timezone ?: "UTC"
        return try { java.time.ZoneId.of(tz); tz } catch (_: Exception) { "UTC" }
    }
}
