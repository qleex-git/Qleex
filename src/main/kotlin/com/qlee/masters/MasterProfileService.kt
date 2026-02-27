package com.qlee.masters

import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.exception.NotFoundException
import com.qlee.masters.dto.*
import com.qlee.masters.enums.MasterSort
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import com.qlee.masters.entity.MasterPortfolioPhoto
import com.qlee.masters.entity.MasterProfile
import com.qlee.masters.entity.MasterSchedule
import com.qlee.masters.entity.MasterService
import com.qlee.masters.repository.*
import com.qlee.reviews.repository.ReviewRepository
import com.qlee.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class MasterProfileService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val reviewRepository: ReviewRepository,
) {
    @Cacheable("masters-list", key = "(#q ?: '') + ':' + (#sort?.name ?: 'DEFAULT') + ':' + (#city ?: 'all') + ':' + (#salonId ?: 'none')")
    fun listMasters(
        city: String? = null,
        salonId: UUID? = null,
        q: String? = null,
        sort: MasterSort = MasterSort.DEFAULT,
    ): List<MasterProfileSummaryDto> {
        val projections = masterProfileRepository.searchMasters(
            query = q?.trim()?.takeIf { it.isNotBlank() },
            city = city,
            salonId = salonId,
            sort = sort.name,
        )

        val masterIds = projections.map { it.getId() }
        val servicesByMaster = if (masterIds.isNotEmpty()) {
            masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
                .groupBy { it.master.id!! }
                .mapValues { (_, services) -> services.map { MasterServiceDto.from(it) } }
        } else emptyMap()

        return projections.map { projection ->
            MasterProfileSummaryDto.from(
                projection,
                servicesByMaster[projection.getId()] ?: emptyList(),
            )
        }
    }

    @Cacheable("master-profile", key = "#masterId")
    fun getMasterProfile(masterId: UUID): MasterProfileDto {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        return buildProfileDto(profile)
    }

    fun getMyProfile(user: User): MasterProfileDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found. Create one first.")
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun createProfile(user: User, dto: UpsertMasterProfileDto): MasterProfileDto {
        if (masterProfileRepository.findByUserId(user.id!!) != null) {
            throw BusinessRuleException("Master profile already exists")
        }
        val profile = masterProfileRepository.save(
            MasterProfile(
                user = user,
                displayName = dto.displayName,
                avatarUrl = dto.avatarUrl,
                bio = dto.bio,
                city = dto.city,
                cancellationWindowHours = dto.cancellationWindowHours ?: 24,
                timezone = dto.timezone ?: "Europe/Moscow",
            )
        )
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun updateProfile(user: User, dto: UpsertMasterProfileDto): MasterProfileDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")
        profile.displayName = dto.displayName
        profile.avatarUrl = dto.avatarUrl
        profile.bio = dto.bio
        profile.city = dto.city
        profile.cancellationWindowHours = dto.cancellationWindowHours ?: 24
        profile.timezone = dto.timezone ?: profile.timezone
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun addService(user: User, dto: CreateMasterServiceDto): MasterServiceDto {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.save(
            MasterService(
                master = profile,
                name = dto.title,
                priceKopecks = dto.price * 100,
                durationMinutes = dto.durationMinutes,
            )
        )
        return MasterServiceDto.from(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun updateService(user: User, serviceId: UUID, dto: CreateMasterServiceDto): MasterServiceDto {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")
        service.name = dto.title
        service.priceKopecks = dto.price * 100
        service.durationMinutes = dto.durationMinutes
        masterServiceRepository.save(service)
        return MasterServiceDto.from(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deleteService(user: User, serviceId: UUID) {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")
        service.isActive = false
        masterServiceRepository.save(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun replaceSchedule(user: User, dto: UpsertScheduleDto): List<MasterScheduleDto> {
        val profile = getMasterProfileByUser(user)
        dto.slots.forEach { slot ->
            if (!slot.endTime.isAfter(slot.startTime)) {
                throw BusinessRuleException("End time must be after start time for ${slot.dayOfWeek}")
            }
        }
        masterScheduleRepository.deleteAllByMasterId(profile.id!!)
        val saved = dto.slots.map { slot ->
            masterScheduleRepository.save(
                MasterSchedule(
                    master = profile,
                    dayOfWeek = slot.dayOfWeek,
                    startTime = slot.startTime,
                    endTime = slot.endTime,
                )
            )
        }
        return saved.map { MasterScheduleDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun addPortfolioPhoto(user: User, dto: AddPortfolioPhotoDto): PortfolioPhotoDto {
        val profile = getMasterProfileByUser(user)
        if (masterPortfolioPhotoRepository.countByMasterId(profile.id!!) >= 20) {
            throw BusinessRuleException("Portfolio photo limit reached (max 20)")
        }
        val photo = masterPortfolioPhotoRepository.save(
            MasterPortfolioPhoto(
                master = profile,
                url = dto.url,
                sortOrder = dto.sortOrder,
            )
        )
        return PortfolioPhotoDto.from(photo)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deletePortfolioPhoto(user: User, photoId: UUID) {
        val profile = getMasterProfileByUser(user)
        val photo = masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Photo not found")
        masterPortfolioPhotoRepository.delete(photo)
    }

    fun getMasterProfileByUser(user: User): MasterProfile =
        masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")

    fun buildProfileDto(profile: MasterProfile): MasterProfileDto {
        val services = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(profile.id!!)
            .map { MasterServiceDto.from(it) }
        val schedule = masterScheduleRepository.findAllByMasterId(profile.id!!)
            .map { MasterScheduleDto.from(it) }
        val portfolio = masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
            .map { PortfolioPhotoDto.from(it) }
        val avgRating = reviewRepository.averageRatingByMasterId(profile.id!!)
        val reviewCount = reviewRepository.countByMasterId(profile.id!!)
        return MasterProfileDto.from(profile, services, schedule, portfolio, avgRating, reviewCount)
    }
}
