package com.qleex.favorites

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.favorites.dto.BulkFavoriteRejection
import com.qleex.favorites.dto.BulkFavoriteRejectionReason
import com.qleex.favorites.dto.BulkFavoritesResultDto
import com.qleex.favorites.dto.FavoriteMasterCardDto
import com.qleex.favorites.dto.FavoriteMilestoneData
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Caching
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class FavoriteService(
    private val favoriteRepository: FavoriteRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
    private val outboxService: OutboxService,
    // Trailing-default (Spring injects the @Component; positional test constructions stay valid).
    // Same public-visibility gate the catalog uses — a favorited master who was since banned /
    // suspended / paused / un-approved must drop out of the favorites view.
    private val masterVisibilityPolicy: com.qleex.masters.MasterVisibilityPolicy =
        com.qleex.masters.MasterVisibilityPolicy(com.qleex.masters.MasterCatalogProperties()),
) {
    companion object {
        const val MAX_FAVORITES = 100
        val MILESTONES = listOf(10, 25, 50, 100)

        /** Marks a FAVORITE_ADDED audit row that came from the bulk path, so an
         *  operator reading the log can tell a merge from a deliberate tap. */
        const val AUDIT_METADATA_BULK = """{"source":"BULK"}"""
    }

    @Transactional
    @Caching(evict = [
        CacheEvict(value = ["masters-list"], allEntries = true),
        CacheEvict(value = ["master-profile"], allEntries = true),
    ])
    fun addFavorite(user: User, masterId: UUID) {
        if (favoriteRepository.existsByUserIdAndMasterId(user.id!!, masterId)) return

        if (favoriteRepository.countByUserId(user.id!!) >= MAX_FAVORITES) {
            throw BusinessRuleException("Достигнут лимит избранных (максимум $MAX_FAVORITES)")
        }

        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }

        val oldCount = master.favoritesCount

        // F28: rapid double-tap on the heart icon races the existsBy check.
        // Both calls see false, both reach save, second hits the
        // `favorites_user_id_master_id_key` UNIQUE constraint. Treat as
        // idempotent — the desired end state ("user has favorited master")
        // is already true. No counter increment / milestone fan-out on the
        // duplicate path so cached counts stay accurate.
        try {
            favoriteRepository.save(Favorite(user = user, master = master))
        } catch (_: org.springframework.dao.DataIntegrityViolationException) {
            return
        }
        masterProfileRepository.incrementFavoritesCount(masterId)

        auditService.log(
            "FAVORITE_ADDED", user.id, "MASTER_PROFILE", masterId.toString(),
        )

        val newCount = oldCount + 1
        checkAndPublishMilestone(masterId, master, oldCount, newCount)
    }

    /**
     * Add many masters to a user's favourites in ONE transaction, ONE cache
     * eviction and ONE milestone pass.
     *
     * This exists because the guest → account favourites merge used to issue N
     * sequential `addFavorite` calls: N write transactions, N full evictions of
     * `masters-list` + `master-profile`, N milestone fan-outs. For a visitor who
     * saved 40 masters before signing in that is 40 cache-wide invalidations in
     * a row, which is a self-inflicted thundering herd on the catalog.
     *
     * Contract (see `BulkFavoritesResultDto`):
     *  - **Idempotent.** An id already favourited is `skipped` — never an error,
     *    never a second row.
     *  - **Partial success is a success.** One deleted or banned master must not
     *    fail the whole merge, so every id gets its own verdict and the call is
     *    a 200.
     *  - **The cap is reported, not silently applied.** Ids that do not fit
     *    under `MAX_FAVORITES` come back as `LIMIT_REACHED` rejections.
     *  - **Duplicates collapse.** The payload is de-duplicated first, so a
     *    repeated id is added once and appears in exactly one bucket.
     *  - Request size is capped upstream at `BULK_FAVORITES_MAX_IDS` (400
     *    before this method is entered).
     *
     * Two reads bound the whole batch (`findMasterIdsByUserId` +
     * `countByUserId`) and one fetch-join loads the profiles with their owning
     * users, so the visibility gate does not degenerate into N lazy loads.
     *
     * **Concurrency.** Unlike [addFavorite], this does NOT swallow a
     * `DataIntegrityViolationException` from the unique constraint. Catching it
     * mid-batch would leave the transaction rollback-only and every subsequent
     * write in the loop would fail anyway. The pre-read snapshot plus the
     * de-dup makes a collision possible only when the *same user* runs two
     * merges at once (two tabs); in that case the whole call fails, the caller
     * keeps its local copy, and the retry converges because the ids are then in
     * `alreadyFavorited` and come back as `skipped`.
     */
    @Transactional
    @Caching(evict = [
        CacheEvict(value = ["masters-list"], allEntries = true),
        CacheEvict(value = ["master-profile"], allEntries = true),
    ])
    fun addFavoritesBulk(user: User, masterIds: List<UUID>): BulkFavoritesResultDto {
        val requested = masterIds.distinct()
        if (requested.isEmpty()) {
            return BulkFavoritesResultDto(emptyList(), emptyList(), emptyList())
        }

        val userId = user.id!!
        val alreadyFavorited = favoriteRepository.findMasterIdsByUserId(userId)
        val profiles = masterProfileRepository.findAllByIdInWithUser(requested).associateBy { it.id!! }
        var slotsUsed = favoriteRepository.countByUserId(userId)

        val added = mutableListOf<UUID>()
        val skipped = mutableListOf<UUID>()
        val rejected = mutableListOf<BulkFavoriteRejection>()

        for (masterId in requested) {
            if (masterId in alreadyFavorited) {
                skipped += masterId
                continue
            }

            val master = profiles[masterId]
            // Order matters: the id-specific verdicts are checked BEFORE the cap
            // so a permanently-bad id is reported as such (terminal) instead of
            // being masked by a transient LIMIT_REACHED the caller would retry.
            if (master == null) {
                rejected += BulkFavoriteRejection(masterId, BulkFavoriteRejectionReason.NOT_FOUND)
                continue
            }
            if (!masterVisibilityPolicy.isPubliclyVisible(master)) {
                rejected += BulkFavoriteRejection(masterId, BulkFavoriteRejectionReason.NOT_AVAILABLE)
                continue
            }
            if (slotsUsed >= MAX_FAVORITES) {
                rejected += BulkFavoriteRejection(masterId, BulkFavoriteRejectionReason.LIMIT_REACHED)
                continue
            }

            favoriteRepository.save(Favorite(user = user, master = master))
            masterProfileRepository.incrementFavoritesCount(masterId)
            slotsUsed++
            added += masterId

            // Same event shape as the single-add path — a "who favourited this
            // master" audit query must not have a hole where the bulk path is.
            auditService.log(
                "FAVORITE_ADDED", userId, "MASTER_PROFILE", masterId.toString(),
                metadata = AUDIT_METADATA_BULK,
            )

            // Each distinct master gains at most +1 from one bulk call (the
            // payload is de-duplicated), so one crossing check per added master
            // IS the single milestone pass.
            val oldCount = master.favoritesCount
            checkAndPublishMilestone(masterId, master, oldCount, oldCount + 1)
        }

        return BulkFavoritesResultDto(added, skipped, rejected)
    }

    @Transactional
    @Caching(evict = [
        CacheEvict(value = ["masters-list"], allEntries = true),
        CacheEvict(value = ["master-profile"], allEntries = true),
    ])
    fun removeFavorite(user: User, masterId: UUID) {
        val deleted = favoriteRepository.deleteByUserIdAndMasterId(user.id!!, masterId)
        if (deleted > 0) {
            masterProfileRepository.decrementFavoritesCount(masterId)
        }

        auditService.log(
            "FAVORITE_REMOVED", user.id, "MASTER_PROFILE", masterId.toString(),
        )
    }

    fun getFavoriteIds(userId: UUID): Set<UUID> =
        favoriteRepository.findMasterIdsByUserId(userId)

    @Transactional(readOnly = true)
    fun getFavoriteMasters(user: User): List<MasterProfileSummaryDto> {
        val favorites = favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!)
        if (favorites.isEmpty()) return emptyList()

        val masterIds = favorites.map { it.master.id!! }
        val profiles = masterProfileRepository.findAllById(masterIds).associateBy { it.id!! }

        val servicesByMaster = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
            .groupBy { it.master.id!! }
            .mapValues { (_, services) -> services.map { MasterServiceDto.from(it) } }
        val portfolioByMaster = portfolioPreviewsFor(masterIds)

        // Hide masters that are no longer publicly visible (BLOCKED / PAUSED / reverted
        // to PENDING, or a banned/suspended owning account) after the favorite was added —
        // same gate the catalog enforces. The Favorite row stays; it just drops out of view.
        return favorites.mapNotNull { fav ->
            val profile = profiles[fav.master.id!!]
                ?.takeIf { masterVisibilityPolicy.isPubliclyVisible(it) }
                ?: return@mapNotNull null
            MasterProfileSummaryDto.from(
                profile,
                servicesByMaster[profile.id!!] ?: emptyList(),
                favoritesCount = profile.favoritesCount,
                portfolioPreview = portfolioByMaster[profile.id!!] ?: emptyList(),
            )
        }
    }

    /** Batch portfolio card previews for a set of masters (same shape + cap as
     *  the catalog card). One query for the whole favorites list — no N+1. */
    private fun portfolioPreviewsFor(masterIds: List<UUID>): Map<UUID, List<String>> {
        if (masterIds.isEmpty()) return emptyMap()
        return masterPortfolioPhotoRepository.findPublicPreviewsByMasterIdIn(masterIds)
            .groupBy { it.masterId }
            .mapValues { (_, rows) ->
                rows.take(MasterProfileSummaryDto.CARD_PORTFOLIO_PREVIEW_LIMIT).map { it.displayUrl }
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
        val portfolioByMaster = portfolioPreviewsFor(masterIds)

        // Batch-load last completed bookings. M14 — cap at 500 most recent
        // per client (across all favorite masters). 500 ≈ ~3 visits/week ×
        // 3 years which is well above any realistic favorite-list user.
        // The `completedBookingsCount` derivation is best-effort beyond
        // this cap; for the UI it just means "≥500" — acceptable for a
        // unicorn user, and the favorites card already truncates display.
        val completedBookings = bookingRepository.findCompletedByClientAndMasters(
            user.id!!, masterIds,
            org.springframework.data.domain.PageRequest.of(0, 500),
        )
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
            // Same visibility gate as getFavoriteMasters — don't surface
            // BLOCKED/PAUSED/PENDING or banned-account masters in the enriched list.
            val profile = profiles[mid]
                ?.takeIf { masterVisibilityPolicy.isPubliclyVisible(it) }
                ?: return@mapNotNull null
            val lastBooking = lastBookingByMaster[mid]
            val lastServiceId = lastBooking?.service?.id
            val canBookAgain = lastServiceId != null &&
                (activeServiceIdsByMaster[mid]?.contains(lastServiceId) == true) &&
                profile.isActive

            FavoriteMasterCardDto(
                master = MasterProfileSummaryDto.from(
                    profile,
                    servicesByMaster[mid] ?: emptyList(),
                    favoritesCount = profile.favoritesCount,
                    portfolioPreview = portfolioByMaster[mid] ?: emptyList(),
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

        // M14 — only need the most recent visit; cap at 1.
        val completedBookings = bookingRepository.findCompletedByClientAndMasters(
            user.id!!, listOf(masterId),
            org.springframework.data.domain.PageRequest.of(0, 1),
        )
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

    private fun checkAndPublishMilestone(masterId: UUID, master: MasterProfile, oldCount: Int, newCount: Int) {
        val crossed = MILESTONES.firstOrNull { oldCount < it && newCount >= it } ?: return
        outboxService.publish(
            DomainEvent.FavoriteMilestone(
                aggregateId = masterId,
                data = FavoriteMilestoneData(
                    masterId = masterId,
                    masterChatId = master.user.telegramMasterChatId,
                    milestone = crossed,
                    masterDisplayName = master.displayName,
                ),
            ),
        )
    }
}

/**
 * F44 — every field MUST be the viewer's own relationship with the master.
 *
 * `GET /api/v1/app/masters/{masterId}/viewer-context` is intentionally
 * authenticated-only without a role guard so that any signed-in user can ask
 * "do I have this master favorited / what was my last booking with them?".
 * The trade is acceptable while every field describes the **viewer's** state
 * — never private data about the master that other clients do not already
 * see in the public profile. Adding fields here that leak master-side
 * information (revenue, internal flags, banned state, contact info) would
 * regress this trade-off and turn a benign relationship endpoint into an
 * IDOR vector. Service-layer queries already scope by `user.id` (see
 * [FavoriteService.getViewerContext]); this contract pins the DTO shape
 * itself.
 */
data class ViewerContextDto(
    val isFavorite: Boolean,
    val lastBookedServiceTitle: String?,
    val lastBookedServiceId: UUID?,
    val lastBookedAt: Instant?,
    val completedBookingsCount: Int,
    val canBookAgain: Boolean,
)
