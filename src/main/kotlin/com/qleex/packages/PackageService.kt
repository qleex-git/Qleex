package com.qleex.packages

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.packages.dto.ClientPackageDto
import com.qleex.packages.dto.CreateServicePackageDto
import com.qleex.packages.dto.ServicePackageDto
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.entity.ServicePackage
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.packages.repository.ServicePackageRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class PackageService(
    private val servicePackageRepository: ServicePackageRepository,
    private val clientPackageRepository: ClientPackageRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterProfileService: MasterProfileService,
    private val clock: Clock,
) {
    companion object {
        const val MAX_PACKAGES_PER_MASTER = 20
    }

    @Transactional
    fun createPackage(user: User, dto: CreateServicePackageDto): ServicePackageDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(dto.serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")
        if (!service.isActive) throw BusinessRuleException("Услуга неактивна")
        if (servicePackageRepository.countByMasterIdAndIsActiveTrue(profile.id!!) >= MAX_PACKAGES_PER_MASTER)
            throw BusinessRuleException("Максимум $MAX_PACKAGES_PER_MASTER пакетов")
        val pkg = servicePackageRepository.save(
            ServicePackage(
                master = profile,
                service = service,
                name = dto.name.trim(),
                description = dto.description?.trim()?.ifBlank { null },
                sessionsTotal = dto.sessionsTotal,
                priceKopecks = dto.price.toLong() * 100L,
                validDays = dto.validDays,
            ),
        )
        return ServicePackageDto.from(pkg)
    }

    @Transactional
    fun updatePackage(user: User, packageId: UUID, dto: CreateServicePackageDto): ServicePackageDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val pkg = servicePackageRepository.findByIdAndMasterId(packageId, profile.id!!)
            ?: throw NotFoundException("Пакет не найден")
        pkg.name = dto.name.trim()
        pkg.description = dto.description?.trim()?.ifBlank { null }
        pkg.sessionsTotal = dto.sessionsTotal
        pkg.priceKopecks = dto.price.toLong() * 100L
        pkg.validDays = dto.validDays
        return ServicePackageDto.from(servicePackageRepository.save(pkg))
    }

    @Transactional
    fun deletePackage(user: User, packageId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val pkg = servicePackageRepository.findByIdAndMasterId(packageId, profile.id!!)
            ?: throw NotFoundException("Пакет не найден")
        pkg.isActive = false
        servicePackageRepository.save(pkg)
    }

    fun listForMaster(masterId: UUID): List<ServicePackageDto> =
        servicePackageRepository.findByMasterIdAndIsActiveTrueOrderBySortOrder(masterId)
            .map { ServicePackageDto.from(it) }

    fun myMasterPackages(user: User): List<ServicePackageDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        return listForMaster(profile.id!!)
    }

    @Transactional
    fun purchasePackage(user: User, packageId: UUID): ClientPackageDto {
        val pkg = servicePackageRepository.findById(packageId)
            .orElseThrow { NotFoundException("Пакет не найден") }
        if (!pkg.isActive) throw BusinessRuleException("Пакет недоступен")
        val now = Instant.now(clock)
        val clientPkg = clientPackageRepository.save(
            ClientPackage(
                client = user,
                packageDef = pkg,
                master = pkg.master,
                service = pkg.service,
                sessionsTotal = pkg.sessionsTotal,
                sessionsRemaining = pkg.sessionsTotal,
                priceKopecks = pkg.priceKopecks,
                expiresAt = now.plus(Duration.ofDays(pkg.validDays.toLong())),
            ),
        )
        return ClientPackageDto.from(clientPkg)
    }

    fun myPackages(user: User): List<ClientPackageDto> =
        clientPackageRepository.findByClientIdAndStatusOrderByExpiresAtAsc(user.id!!, ClientPackageStatus.ACTIVE)
            .map { ClientPackageDto.from(it) }

    fun getPackage(user: User, packageId: UUID): ClientPackageDto {
        val pkg = clientPackageRepository.findById(packageId)
            .orElseThrow { NotFoundException("Пакет не найден") }
        if (pkg.client.id != user.id) throw NotFoundException("Пакет не найден")
        return ClientPackageDto.from(pkg)
    }

    @Transactional
    fun consumeSession(clientPackageId: UUID, masterId: UUID, serviceId: UUID): ClientPackage {
        val cp = clientPackageRepository.findByIdForUpdate(clientPackageId)
            ?: throw NotFoundException("Пакет не найден")
        if (cp.status != ClientPackageStatus.ACTIVE)
            throw BusinessRuleException("Пакет не активен")
        if (cp.expiresAt.isBefore(Instant.now(clock)))
            throw BusinessRuleException("Пакет истёк")
        if (cp.master.id != masterId || cp.service.id != serviceId)
            throw BusinessRuleException("Пакет не подходит для этой записи")
        if (cp.sessionsRemaining <= 0)
            throw BusinessRuleException("Сессии пакета исчерпаны")
        cp.sessionsRemaining -= 1
        if (cp.sessionsRemaining == 0) {
            cp.status = ClientPackageStatus.COMPLETED
            cp.completedAt = Instant.now(clock)
        }
        return clientPackageRepository.save(cp)
    }

    @Transactional
    fun restoreSession(clientPackageId: UUID) {
        val cp = clientPackageRepository.findByIdForUpdate(clientPackageId) ?: return
        if (cp.sessionsRemaining >= cp.sessionsTotal) return // idempotent
        cp.sessionsRemaining += 1
        if (cp.status == ClientPackageStatus.COMPLETED) {
            cp.status = ClientPackageStatus.ACTIVE
            cp.completedAt = null
        }
        clientPackageRepository.save(cp)
    }

    /**
     * Expire all client packages whose expiresAt has passed and status is ACTIVE.
     * @return the number of packages expired
     */
    @Transactional
    fun expirePackages(): Int {
        val expired = clientPackageRepository.findExpired(ClientPackageStatus.ACTIVE, Instant.now(clock))
        if (expired.isEmpty()) return 0
        expired.forEach { it.status = ClientPackageStatus.EXPIRED }
        clientPackageRepository.saveAll(expired)
        return expired.size
    }

    fun getEligibleForBooking(userId: UUID, masterId: UUID, serviceId: UUID): List<ClientPackageDto> =
        clientPackageRepository.findByClientIdAndMasterIdAndServiceIdAndStatus(
            userId, masterId, serviceId, ClientPackageStatus.ACTIVE,
        ).filter { it.expiresAt.isAfter(Instant.now(clock)) && it.sessionsRemaining > 0 }
            .map { ClientPackageDto.from(it) }
}
