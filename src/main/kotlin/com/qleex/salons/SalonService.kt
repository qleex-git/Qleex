package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.dto.ReviewDto
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.salons.dto.CreateSalonDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.SalonListingDto
import com.qleex.salons.dto.SalonReviewsPageDto
import com.qleex.salons.dto.UpdateSalonDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.cache.annotation.Cacheable
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class SalonService(
    private val salonRepository: SalonRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val reviewRepository: ReviewRepository,
) {

    fun getSalon(salonId: UUID): SalonDto {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val count = masterProfileRepository.countBySalonId(salonId)
        val avgRating = reviewRepository.averageRatingBySalonId(salonId)
        val reviewCount = reviewRepository.countApprovedBySalonId(salonId)
        return SalonDto.from(salon, count, avgRating, reviewCount)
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

    // TODO: replace full table scan with paginated DB query (city/q filters in SQL)
    @Cacheable("public-salons")
    fun listPublicSalons(city: String?, q: String?, page: Int, size: Int): List<SalonListingDto> {
        val salons = salonRepository.findAllByIsActiveTrue()
        val ownerIds = salons.map { it.owner.id!! }
        val ownerProfiles = masterProfileRepository.findAllByUserIdIn(ownerIds)
            .associateBy { it.user.id!! }

        val filtered = salons.filter { salon ->
            val profile = ownerProfiles[salon.owner.id!!]
            val matchCity = city.isNullOrBlank() ||
                profile?.city?.lowercase()?.contains(city.lowercase()) == true
            val matchName = q.isNullOrBlank() ||
                salon.name.lowercase().contains(q.lowercase())
            matchCity && matchName
        }

        val paged = filtered.drop(page * size).take(size)
        val salonIds = paged.map { it.id!! }

        val mastersByS = salonIds.associateWith { sid ->
            salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(sid)
        }
        val allMasterIds = mastersByS.values.flatten().map { it.id!! }
        val servicesByMaster = salonMasterServiceRepository
            .findAllBySalonMasterIdInAndIsActiveTrue(allMasterIds)
            .groupBy { it.salonMaster.id!! }

        return paged.map { salon ->
            val profile = ownerProfiles[salon.owner.id!!]
            val masters = mastersByS[salon.id!!].orEmpty()
            val topServices = masters.flatMap { m ->
                servicesByMaster[m.id!!].orEmpty().map { it.name() }
            }.distinct().take(5)
            val avgRating = reviewRepository.averageRatingBySalonId(salon.id!!)
            val reviewCount = reviewRepository.countApprovedBySalonId(salon.id!!)

            SalonListingDto(
                id = salon.id!!,
                name = salon.name,
                logoUrl = salon.logoUrl,
                city = profile?.city,
                masterCount = masters.size,
                avgRating = avgRating,
                reviewCount = reviewCount,
                topServices = topServices,
                createdAt = salon.createdAt,
            )
        }
    }

    fun getSalonReviews(salonId: UUID, page: Int, size: Int): SalonReviewsPageDto {
        salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val cappedSize = size.coerceIn(1, 50)
        val reviewsPage = reviewRepository.findApprovedBySalonId(salonId, PageRequest.of(page, cappedSize))
        val avgRating = reviewRepository.averageRatingBySalonId(salonId)
        val totalCount = reviewRepository.countApprovedBySalonId(salonId)
        return SalonReviewsPageDto(
            salonId = salonId,
            avgRating = avgRating,
            reviewCount = totalCount,
            reviews = reviewsPage.content.map { ReviewDto.from(it) },
            page = page,
            totalPages = reviewsPage.totalPages,
        )
    }

    fun resolveOwnerTimezone(owner: User): String {
        val profile = masterProfileRepository.findByUserId(owner.id!!)
        val tz = profile?.timezone ?: "UTC"
        return try { java.time.ZoneId.of(tz); tz } catch (_: Exception) { "UTC" }
    }
}
