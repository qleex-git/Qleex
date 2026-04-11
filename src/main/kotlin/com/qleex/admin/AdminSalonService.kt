package com.qleex.admin

import com.qleex.audit.AuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class AdminSalonService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val auditService: AuditService,
    private val clock: Clock,
) {

    @Transactional(readOnly = true)
    fun listSalons(page: Int, size: Int, q: String?): Page<AdminSalonSummaryDto> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        val salons = if (!q.isNullOrBlank()) {
            salonRepository.findAllByNameContainingIgnoreCase(q.trim(), pageable)
        } else {
            salonRepository.findAll(pageable)
        }
        val salonIds = salons.content.mapNotNull { it.id }
        val countsMap: Map<UUID, Int> = if (salonIds.isEmpty()) {
            emptyMap()
        } else {
            salonMasterRepository.countsBySalonIds(salonIds)
                .associate { row -> (row[0] as UUID) to (row[1] as Number).toInt() }
        }
        return salons.map { salon ->
            AdminSalonSummaryDto(
                id = salon.id!!,
                name = salon.name,
                ownerName = salon.owner.name,
                logoUrl = salon.logoUrl,
                isActive = salon.isActive,
                deletionRequested = salon.deletionRequestedAt != null,
                masterCount = countsMap[salon.id!!] ?: 0,
                createdAt = salon.createdAt,
            )
        }
    }

    @Transactional(readOnly = true)
    fun getSalonDetail(id: UUID): AdminSalonDetailDto {
        val salon = salonRepository.findById(id)
            .orElseThrow { NotFoundException("Салон не найден") }
        val masters = salonMasterRepository.findAllBySalonId(salon.id!!)
        return AdminSalonDetailDto(
            id = salon.id!!,
            name = salon.name,
            ownerName = salon.owner.name,
            ownerId = salon.owner.id!!,
            logoUrl = salon.logoUrl,
            description = salon.description,
            isActive = salon.isActive,
            deletionRequestedAt = salon.deletionRequestedAt,
            deletionFinalizedAt = salon.deletionFinalizedAt,
            masterCount = masters.size,
            activeMasterCount = masters.count { it.isActive },
            masters = masters.map { AdminSalonMasterRow(it.id!!, it.displayName, it.isActive) },
            createdAt = salon.createdAt,
        )
    }

    @Transactional
    fun forcePause(admin: User, salonId: UUID) {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        salon.isActive = false
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)
        auditService.log("ADMIN_SALON_FORCE_PAUSED", admin.id, "SALON", salonId.toString())
    }

    @Transactional
    fun forceUnpause(admin: User, salonId: UUID) {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        salon.isActive = true
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)
        auditService.log("ADMIN_SALON_FORCE_UNPAUSED", admin.id, "SALON", salonId.toString())
    }

    @Transactional
    fun forceDelete(admin: User, salonId: UUID) {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        salon.name = "Удалённый салон"
        salon.logoUrl = null
        salon.description = null
        salon.isActive = false
        salon.deletionFinalizedAt = Instant.now(clock)
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)

        val masters = salonMasterRepository.findAllBySalonId(salon.id!!)
        for (sm in masters) {
            sm.isActive = false
            sm.updatedAt = Instant.now(clock)
            salonMasterRepository.save(sm)
        }
        auditService.log("ADMIN_SALON_FORCE_DELETED", admin.id, "SALON", salonId.toString())
    }
}
