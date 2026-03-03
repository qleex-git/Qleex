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
            .orElseThrow { NotFoundException("Salon not found") }
        val count = masterProfileRepository.countBySalonId(salonId)
        return SalonDto.from(salon, count)
    }

    fun getMySalon(owner: User): SalonDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Salon not found")
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }

    @Transactional
    fun createSalon(owner: User, dto: CreateSalonDto): SalonDto {
        if (salonRepository.findByOwnerId(owner.id!!) != null) {
            throw BusinessRuleException("Salon already exists for this user")
        }
        val salon = salonRepository.save(
            Salon(
                name = dto.name,
                owner = owner,
                logoUrl = dto.logoUrl,
                primaryColor = dto.primaryColor ?: "#000000",
            )
        )
        return SalonDto.from(salon, 0)
    }

    @Transactional
    fun updateSalon(owner: User, dto: UpdateSalonDto): SalonDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Salon not found")
        dto.name?.let { salon.name = it }
        dto.logoUrl?.let { salon.logoUrl = it }
        dto.primaryColor?.let { salon.primaryColor = it }
        salon.updatedAt = Instant.now()
        salonRepository.save(salon)
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }

    @Transactional
    fun inviteMaster(owner: User, masterUserId: UUID) {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Salon not found")
        val profile = masterProfileRepository.findByUserId(masterUserId)
            ?: throw NotFoundException("Master profile not found")
        if (profile.salon != null) {
            throw BusinessRuleException("Master already belongs to a salon")
        }
        profile.salon = salon
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
    }

    @Transactional
    fun removeMaster(owner: User, masterUserId: UUID) {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Salon not found")
        val profile = masterProfileRepository.findByUserId(masterUserId)
            ?: throw NotFoundException("Master profile not found")
        if (profile.salon?.id != salon.id) {
            throw BusinessRuleException("Master does not belong to this salon")
        }
        profile.salon = null
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
    }
}
