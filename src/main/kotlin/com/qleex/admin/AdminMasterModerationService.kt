package com.qleex.admin

import com.qleex.admin.dto.AdminMasterModerationDto
import com.qleex.admin.dto.FeaturedMasterDto
import com.qleex.admin.dto.ModerateMasterDto
import com.qleex.admin.dto.ModeratePortfolioDto
import com.qleex.admin.dto.ToggleFeaturedDto
import com.qleex.admin.dto.VerifyAddressAction
import com.qleex.admin.dto.VerifyAddressDto
import com.qleex.audit.AdminAuditService
import com.qleex.bookings.BookingLifecycleCommandService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.cache.annotation.CacheEvict
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

@Service
class AdminMasterModerationService(
    private val masterRepository: MasterProfileRepository,
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val bookingRepository: BookingRepository,
    private val bookingLifecycleCommandService: BookingLifecycleCommandService,
    private val notificationService: NotificationService,
    private val adminAuditService: AdminAuditService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    @CacheEvict(value = ["masters-list"], allEntries = true)
    fun toggleFeatured(masterId: UUID, dto: ToggleFeaturedDto, actor: User, request: HttpServletRequest): FeaturedMasterDto {
        val master = masterRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        master.isFeatured = dto.featured
        master.updatedAt = clock.instant()
        masterRepository.save(master)
        adminAuditService.logWriteAction(
            action = "TOGGLE_FEATURED", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
        )
        return FeaturedMasterDto(masterId, master.isFeatured)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun moderatePortfolioPhoto(photoId: UUID, dto: ModeratePortfolioDto, actor: User, request: HttpServletRequest) {
        val photo = portfolioPhotoRepository.findById(photoId)
            .orElseThrow { NotFoundException("Фото не найдено") }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")

        val oldStatus = photo.moderationStatus.name
        photo.moderationStatus = dto.status
        portfolioPhotoRepository.save(photo)
        adminAuditService.logDangerousAction(
            action = "MODERATE_PORTFOLIO", actor = actor, request = request,
            entityType = "PORTFOLIO_PHOTO", entityId = photoId.toString(), reason = reason,
            oldValue = oldStatus, newValue = dto.status.name,
        )
    }

    /**
     * Resolve a master address from the verification queue. APPROVE marks it
     * trusted as-is; SNAP overwrites coordinates/address with the chosen geocoder
     * match (→ VERIFIED); REJECT keeps it flagged (reason audited). Audited as a
     * dangerous action with old/new status — mirrors [moderatePortfolioPhoto].
     */
    @Transactional
    // SNAP rewrites the public address/coords, so the slug-keyed public profile
    // cache must be evicted too (every other public-content mutator does).
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun verifyAddress(masterId: UUID, dto: VerifyAddressDto, actor: User, request: HttpServletRequest) {
        val master = masterRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")

        val oldStatus = master.addressVerification.name
        when (dto.action) {
            VerifyAddressAction.APPROVE ->
                master.addressVerification = AddressVerificationStatus.VERIFIED

            VerifyAddressAction.REJECT ->
                // Keep flagged; the audit reason records why. Master follow-up is out-of-band.
                master.addressVerification = AddressVerificationStatus.NEEDS_VERIFICATION

            VerifyAddressAction.SNAP -> {
                val lat = dto.latitude
                val lng = dto.longitude
                if (lat == null || lng == null) {
                    throw BusinessRuleException("Для SNAP нужны координаты (latitude/longitude)")
                }
                if (lat !in -90.0..90.0 || lng !in -180.0..180.0) {
                    throw BusinessRuleException("Некорректные координаты")
                }
                master.latitude = lat
                master.longitude = lng
                dto.address?.takeIf { it.isNotBlank() }?.let { master.address = it }
                dto.shortAddress?.let { master.shortAddress = it }
                master.geoSource = GeoSource.GEOCODER
                master.precisionLevel = PrecisionLevel.EXACT
                master.geoUpdatedAt = clock.instant()
                master.addressVerification = AddressVerificationStatus.VERIFIED
            }
        }
        master.updatedAt = clock.instant()
        masterRepository.save(master)
        adminAuditService.logDangerousAction(
            action = "VERIFY_MASTER_ADDRESS", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(), reason = reason,
            oldValue = oldStatus, newValue = master.addressVerification.name,
        )
    }

    // ── V23 master-PROFILE moderation ────────────────────────────────────────

    /** Moderation queue, oldest-first (submitted_at ASC). Defaults PENDING at the controller. */
    @Transactional(readOnly = true)
    fun listModerationQueue(status: MasterModerationStatus, page: Int, size: Int): List<AdminMasterModerationDto> {
        val pageable = PageRequest.of(
            page, size,
            // Oldest-submitted first (SLA fairness); id as the total-order tiebreaker.
            Sort.by(Sort.Direction.ASC, "submittedAt").and(Sort.by(Sort.Direction.ASC, "id")),
        )
        return masterRepository.findAllByModerationStatus(status, pageable)
            .content.map { AdminMasterModerationDto.from(it) }
    }

    /**
     * City-requests queue: masters whose chosen city isn't on the platform yet
     * (cityId IS NULL — they picked "моего города нет в списке" with a DaData-verified
     * city). Read-only — surfaces demand so ops can decide which city to launch next.
     * Newest-first.
     */
    @Transactional(readOnly = true)
    fun listCityRequests(page: Int, size: Int): List<AdminMasterModerationDto> {
        val pageable = PageRequest.of(page, size)
        return masterRepository.findAllByCityIdIsNullAndIsActiveTrueOrderByCreatedAtDesc(pageable)
            .content.map { AdminMasterModerationDto.from(it) }
    }

    /**
     * PENDING → APPROVED. Idempotent under a row lock: a second concurrent approve
     * sees APPROVED and 409s (single winner). Clears any prior rejection reason.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun approve(masterId: UUID, actor: User, request: HttpServletRequest): AdminMasterModerationDto {
        val master = masterRepository.findByIdForUpdate(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        if (master.moderationStatus != MasterModerationStatus.PENDING) {
            throw BusinessRuleException("Профиль не находится на модерации (текущий статус: ${master.moderationStatus.name})")
        }
        val old = master.moderationStatus.name
        master.moderationStatus = MasterModerationStatus.APPROVED
        master.moderationReasonCategory = null
        master.moderationReasonNote = null
        master.moderatedAt = clock.instant()
        master.moderatedBy = actor.id
        master.updatedAt = clock.instant()
        masterRepository.save(master)

        adminAuditService.logDangerousAction(
            action = "APPROVE_MASTER_PROFILE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
            reason = "approved", oldValue = old, newValue = master.moderationStatus.name,
        )
        notifyBestEffort { notificationService.notifyMasterProfileApproved(master.user.telegramMasterChatId) }
        return AdminMasterModerationDto.from(master)
    }

    /**
     * PENDING → REJECTED with category + note (shown to the master, who can edit
     * and resubmit). 409 on any non-PENDING source state.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun reject(masterId: UUID, dto: ModerateMasterDto, actor: User, request: HttpServletRequest): AdminMasterModerationDto {
        val note = dto.note.trim()
        if (note.isBlank()) throw BusinessRuleException("Комментарий модератора обязателен")
        val master = masterRepository.findByIdForUpdate(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        if (master.moderationStatus != MasterModerationStatus.PENDING) {
            throw BusinessRuleException("Профиль не находится на модерации (текущий статус: ${master.moderationStatus.name})")
        }
        val old = master.moderationStatus.name
        master.moderationStatus = MasterModerationStatus.REJECTED
        master.moderationReasonCategory = dto.category
        master.moderationReasonNote = note
        master.moderatedAt = clock.instant()
        master.moderatedBy = actor.id
        master.updatedAt = clock.instant()
        masterRepository.save(master)

        adminAuditService.logDangerousAction(
            action = "REJECT_MASTER_PROFILE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
            reason = "${dto.category.name}: $note", oldValue = old, newValue = master.moderationStatus.name,
        )
        notifyBestEffort {
            notificationService.notifyMasterProfileRejected(master.user.telegramMasterChatId, note)
        }
        return AdminMasterModerationDto.from(master)
    }

    /**
     * Any non-BLOCKED → BLOCKED. Cancels the master's future non-terminal
     * bookings via the standard admin-cancel path (clients get the normal
     * cancellation notification), then notifies the master. 409 if already
     * BLOCKED. Reversible via [unblock] (BLOCKED → APPROVED) — the cancelled
     * bookings are NOT restored on unblock.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun block(masterId: UUID, dto: ModerateMasterDto, actor: User, request: HttpServletRequest): AdminMasterModerationDto {
        val note = dto.note.trim()
        if (note.isBlank()) throw BusinessRuleException("Комментарий модератора обязателен")
        val master = masterRepository.findByIdForUpdate(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        if (master.moderationStatus == MasterModerationStatus.BLOCKED) {
            throw BusinessRuleException("Профиль уже заблокирован")
        }
        val old = master.moderationStatus.name
        master.moderationStatus = MasterModerationStatus.BLOCKED
        master.moderationReasonCategory = dto.category
        master.moderationReasonNote = note
        master.moderatedAt = clock.instant()
        master.moderatedBy = actor.id
        master.updatedAt = clock.instant()
        masterRepository.save(master)

        // Cancel future non-terminal bookings so clients get the standard
        // cancellation notification. Reuses the admin-cancel path (publishes the
        // BookingCancelled outbox event). Each cancel runs in its OWN
        // transaction (REQUIRES_NEW) so a single cancel failure rolls back only
        // that booking — it can NOT mark this @Transactional block()'s shared
        // transaction rollback-only and abort the BLOCKED save / remaining
        // cancellations (which a REQUIRED inner tx would, via
        // UnexpectedRollbackException on commit).
        val futureBookingIds = bookingRepository.findFutureNonTerminalBookingIdsByMaster(
            masterId = masterId,
            now = clock.instant(),
            statuses = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED),
        )
        var cancelled = 0
        futureBookingIds.forEach { bookingId ->
            try {
                bookingLifecycleCommandService.adminCancelBookingInNewTx(
                    bookingId = bookingId,
                    reason = "Профиль мастера заблокирован",
                    actor = actor,
                )
                cancelled++
            } catch (e: Exception) {
                // One booking failing to cancel must not abort the block or the
                // rest of the cancellations.
                log.warn("block: failed to cancel booking {} for blocked master {}: {}", bookingId, masterId, e.message)
            }
        }

        adminAuditService.logDangerousAction(
            action = "BLOCK_MASTER_PROFILE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
            reason = "${dto.category.name}: $note (cancelled $cancelled future bookings)",
            oldValue = old, newValue = master.moderationStatus.name,
        )
        notifyBestEffort {
            notificationService.notifyMasterProfileBlocked(master.user.telegramMasterChatId, note)
        }
        return AdminMasterModerationDto.from(master)
    }

    /**
     * BLOCKED → APPROVED — reverses a block, restoring the master to the public
     * catalogue and clearing the moderation reason. Row-locked; 409 if the
     * profile is not currently BLOCKED. Previously-cancelled bookings are NOT
     * restored (clients were already notified) — the master rebuilds their own
     * schedule. The reason is recorded in the audit chain and the master is
     * notified that their profile is live again.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun unblock(masterId: UUID, reason: String, actor: User, request: HttpServletRequest): AdminMasterModerationDto {
        val note = reason.trim()
        if (note.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")
        val master = masterRepository.findByIdForUpdate(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        if (master.moderationStatus != MasterModerationStatus.BLOCKED) {
            throw BusinessRuleException("Профиль не заблокирован (текущий статус: ${master.moderationStatus.name})")
        }
        val old = master.moderationStatus.name
        master.moderationStatus = MasterModerationStatus.APPROVED
        master.moderationReasonCategory = null
        master.moderationReasonNote = null
        master.moderatedAt = clock.instant()
        master.moderatedBy = actor.id
        master.updatedAt = clock.instant()
        masterRepository.save(master)

        adminAuditService.logDangerousAction(
            action = "UNBLOCK_MASTER_PROFILE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
            reason = note, oldValue = old, newValue = master.moderationStatus.name,
        )
        notifyBestEffort { notificationService.notifyMasterProfileUnblocked(master.user.telegramMasterChatId) }
        return AdminMasterModerationDto.from(master)
    }

    /**
     * APPROVED → PAUSED — a soft hide: the master vanishes from every public surface
     * (only APPROVED is visible) WITH a reason shown to them, but existing bookings are
     * NOT cancelled and the account is untouched (softer than [block]). Row-locked; 409
     * on any non-APPROVED source state. Reversible via [unpause].
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun pause(masterId: UUID, dto: ModerateMasterDto, actor: User, request: HttpServletRequest): AdminMasterModerationDto {
        val note = dto.note.trim()
        if (note.isBlank()) throw BusinessRuleException("Комментарий модератора обязателен")
        val master = masterRepository.findByIdForUpdate(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        if (master.moderationStatus != MasterModerationStatus.APPROVED) {
            throw BusinessRuleException("Профиль можно поставить на паузу только из статуса APPROVED (текущий: ${master.moderationStatus.name})")
        }
        val old = master.moderationStatus.name
        master.moderationStatus = MasterModerationStatus.PAUSED
        master.moderationReasonCategory = dto.category
        master.moderationReasonNote = note
        master.moderatedAt = clock.instant()
        master.moderatedBy = actor.id
        master.updatedAt = clock.instant()
        masterRepository.save(master)

        // Deliberately NO booking cancellation — a pause is a soft hide, existing bookings survive.
        adminAuditService.logDangerousAction(
            action = "PAUSE_MASTER_PROFILE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
            reason = "${dto.category.name}: $note", oldValue = old, newValue = master.moderationStatus.name,
        )
        notifyBestEffort {
            notificationService.notifyMasterProfilePaused(master.user.telegramMasterChatId, note)
        }
        return AdminMasterModerationDto.from(master)
    }

    /**
     * PAUSED → APPROVED — reverses a pause, restoring the master to the public catalogue
     * and clearing the moderation reason. Row-locked; 409 if the profile is not PAUSED.
     * (No bookings were cancelled on pause, so there is nothing to restore.)
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun unpause(masterId: UUID, actor: User, request: HttpServletRequest): AdminMasterModerationDto {
        val master = masterRepository.findByIdForUpdate(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        if (master.moderationStatus != MasterModerationStatus.PAUSED) {
            throw BusinessRuleException("Профиль не на паузе (текущий статус: ${master.moderationStatus.name})")
        }
        val old = master.moderationStatus.name
        master.moderationStatus = MasterModerationStatus.APPROVED
        master.moderationReasonCategory = null
        master.moderationReasonNote = null
        master.moderatedAt = clock.instant()
        master.moderatedBy = actor.id
        master.updatedAt = clock.instant()
        masterRepository.save(master)

        adminAuditService.logDangerousAction(
            action = "UNPAUSE_MASTER_PROFILE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
            reason = "unpaused", oldValue = old, newValue = master.moderationStatus.name,
        )
        notifyBestEffort { notificationService.notifyMasterProfileUnpaused(master.user.telegramMasterChatId) }
        return AdminMasterModerationDto.from(master)
    }

    /** A notification failure must never roll back the moderation transaction. */
    private inline fun notifyBestEffort(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log.warn("master-moderation notification failed (non-fatal): {}", e.message)
        }
    }
}
