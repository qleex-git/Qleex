package com.qleex.favorites

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.favorites.dto.FavoriteMasterCardDto
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class FavoriteService(
    private val favoriteRepository: FavoriteRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
) {
    companion object {
        const val MAX_FAVORITES = 100
    }

    @Transactional
    fun addFavorite(user: User, masterId: UUID) {
        if (favoriteRepository.existsByUserIdAndMasterId(user.id!!, masterId)) return

        if (favoriteRepository.countByUserId(user.id!!) >= MAX_FAVORITES) {
            throw BusinessRuleException("Maximum $MAX_FAVORITES favorites reached")
        }

        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }

        favoriteRepository.save(Favorite(user = user, master = master))

        auditService.log(
            "FAVORITE_ADDED", user.id, "MASTER_PROFILE", masterId.toString(),
        )
    }

    @Transactional
    fun removeFavorite(user: User, masterId: UUID) {
        favoriteRepository.deleteByUserIdAndMasterId(user.id!!, masterId)

        auditService.log(
            "FAVORITE_REMOVED", user.id, "MASTER_PROFILE", masterId.toString(),
        )
    }

    fun getFavoriteIds(userId: UUID): Set<UUID> =
        favoriteRepository.findMasterIdsByUserId(userId)

    fun getFavoriteMasters(user: User): List<MasterProfileSummaryDto> {
        val favorites = favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!)
        if (favorites.isEmpty()) return emptyList()

        val masterIds = favorites.map { it.master.id!! }
        val profiles = masterProfileRepository.findAllById(masterIds).associateBy { it.id!! }

        val servicesByMaster = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
            .groupBy { it.master.id!! }
            .mapValues { (_, services) -> services.map { MasterServiceDto.from(it) } }

        return favorites.mapNotNull { fav ->
            val profile = profiles[fav.master.id!!] ?: return@mapNotNull null
            MasterProfileSummaryDto.from(
                profile,
                servicesByMaster[profile.id!!] ?: emptyList(),
            )
        }
    }

    @Transactional(readOnly = true)
    fun getFavoriteMastersEnriched(user: User): List<FavoriteMasterCardDto> {
        val favorites = favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!)
        if (favorites.isEmpty()) return emptyList()

        val masterIds = favorites.map { it.master.id!! }
        val profiles = masterProfileRepository.findAllById(masterIds).associateBy { it.id!! }

        val servicesByMaster = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
            .groupBy { it.master.id!! }
            .mapValues { (_, services) -> services.map { MasterServiceDto.from(it) } }

        // Batch-load last completed bookings
        val completedBookings = bookingRepository.findCompletedByClientAndMasters(user.id!!, masterIds)
        val lastBookingByMaster = completedBookings.groupBy { it.master.id!! }
            .mapValues { (_, bookings) -> bookings.first() } // already sorted DESC
        val completedCountByMaster = completedBookings.groupBy { it.master.id!! }
            .mapValues { (_, bookings) -> bookings.size }

        // Active service IDs per master (for canBookAgain check)
        val activeServiceIdsByMaster = servicesByMaster.mapValues { (_, services) ->
            services.map { it.id }.toSet()
        }

        return favorites.mapNotNull { fav ->
            val mid = fav.master.id!!
            val profile = profiles[mid] ?: return@mapNotNull null
            val lastBooking = lastBookingByMaster[mid]
            val lastServiceId = lastBooking?.service?.id
            val canBookAgain = lastServiceId != null &&
                (activeServiceIdsByMaster[mid]?.contains(lastServiceId) == true) &&
                profile.isActive

            FavoriteMasterCardDto(
                master = MasterProfileSummaryDto.from(
                    profile,
                    servicesByMaster[mid] ?: emptyList(),
                ),
                lastBookedServiceTitle = lastBooking?.service?.name,
                lastBookedServiceId = lastServiceId,
                lastBookedAt = lastBooking?.startsAt,
                completedBookingsCount = completedCountByMaster[mid] ?: 0,
                canBookAgain = canBookAgain,
                favoritedAt = fav.createdAt,
            )
        }
    }

    @Transactional(readOnly = true)
    fun getViewerContext(user: User, masterId: UUID): ViewerContextDto {
        val isFavorite = favoriteRepository.existsByUserIdAndMasterId(user.id!!, masterId)

        val completedBookings = bookingRepository.findCompletedByClientAndMasters(user.id!!, listOf(masterId))
        val lastBooking = completedBookings.firstOrNull()

        val activeServiceIds = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))
            .map { it.id!! }.toSet()

        val lastServiceId = lastBooking?.service?.id
        val canBookAgain = lastServiceId != null && activeServiceIds.contains(lastServiceId)

        return ViewerContextDto(
            isFavorite = isFavorite,
            lastBookedServiceTitle = lastBooking?.service?.name,
            lastBookedServiceId = lastServiceId,
            lastBookedAt = lastBooking?.startsAt,
            completedBookingsCount = completedBookings.size,
            canBookAgain = canBookAgain,
        )
    }
}

data class ViewerContextDto(
    val isFavorite: Boolean,
    val lastBookedServiceTitle: String?,
    val lastBookedServiceId: UUID?,
    val lastBookedAt: Instant?,
    val completedBookingsCount: Int,
    val canBookAgain: Boolean,
)
