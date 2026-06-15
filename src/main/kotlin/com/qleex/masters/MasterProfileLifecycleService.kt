package com.qleex.masters

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.storage.CdnPurgeClient
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class MasterProfileLifecycleService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterProfileService: MasterProfileService,
    private val bookingRepository: BookingRepository,
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val storageService: StorageService,
    private val cdnPurgeClient: CdnPurgeClient,
    private val auditService: AuditService,
    private val clock: Clock,
) {

    companion object {
        private const val DELETION_COOLDOWN_DAYS = 30L
        private const val RESTORE_COOLDOWN_HOURS = 24L
        private val BLOCKING_STATUSES = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED)
    }

    @Transactional
    fun deactivate(user: User): MasterProfileDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        if (!profile.isActive) throw BusinessRuleException("Профиль уже приостановлен")
        if (profile.deletionRequestedAt != null) throw BusinessRuleException("Профиль ожидает удаления")

        profile.isActive = false
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)

        auditService.log("MASTER_PROFILE_DEACTIVATED", user.id, "MASTER_PROFILE", profile.id.toString())
        return masterProfileService.buildProfileDto(profile)
    }

    @Transactional
    fun activate(user: User): MasterProfileDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        if (profile.isActive) throw BusinessRuleException("Профиль уже активен")
        if (profile.deletionRequestedAt != null) throw BusinessRuleException("Профиль ожидает удаления, сначала отмените удаление")
        if (profile.deletionFinalizedAt != null) throw BusinessRuleException("Профиль удалён")

        profile.isActive = true
        profile.deactivatedBySalon = false
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)

        auditService.log("MASTER_PROFILE_ACTIVATED", user.id, "MASTER_PROFILE", profile.id.toString())
        return masterProfileService.buildProfileDto(profile)
    }

    @Transactional
    fun requestDeletion(user: User): MasterProfileDto {
        val profile = masterProfileService.getMasterProfileByUser(user)

        if (profile.deletionRequestedAt != null) throw BusinessRuleException("Удаление уже запрошено")
        if (profile.deletionFinalizedAt != null) throw BusinessRuleException("Профиль уже удалён")

        // Check 24h cooldown after restoration
        if (profile.deletionLastRestoredAt != null) {
            val hoursSinceRestore = ChronoUnit.HOURS.between(profile.deletionLastRestoredAt, Instant.now(clock))
            if (hoursSinceRestore < RESTORE_COOLDOWN_HOURS) {
                throw BusinessRuleException("Повторный запрос на удаление доступен через ${RESTORE_COOLDOWN_HOURS - hoursSinceRestore} ч")
            }
        }

        // Block if active bookings
        val hasBlocking = bookingRepository.existsByMasterIdAndStatusIn(profile.id!!, BLOCKING_STATUSES)
        if (hasBlocking) {
            throw BusinessRuleException("Невозможно удалить профиль при наличии активных записей")
        }

        profile.deletionPreviouslyActive = profile.isActive
        profile.deletionRequestedAt = Instant.now(clock)
        profile.isActive = false
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)

        auditService.log("MASTER_PROFILE_DELETION_REQUESTED", user.id, "MASTER_PROFILE", profile.id.toString())
        return masterProfileService.buildProfileDto(profile)
    }

    @Transactional
    fun restore(user: User): MasterProfileDto {
        val profile = masterProfileService.getMasterProfileByUser(user)

        if (profile.deletionRequestedAt == null) throw BusinessRuleException("Удаление не было запрошено")
        if (profile.deletionFinalizedAt != null) throw BusinessRuleException("Профиль уже удалён, восстановление невозможно")

        profile.isActive = profile.deletionPreviouslyActive ?: true
        profile.deletionRequestedAt = null
        profile.deletionPreviouslyActive = null
        profile.deletionLastRestoredAt = Instant.now(clock)
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)

        auditService.log("MASTER_PROFILE_DELETION_CANCELLED", user.id, "MASTER_PROFILE", profile.id.toString())
        return masterProfileService.buildProfileDto(profile)
    }

    @Transactional
    fun finalizeExpiredDeletions() {
        val cutoff = Instant.now(clock).minus(DELETION_COOLDOWN_DAYS, ChronoUnit.DAYS)
        val profiles = masterProfileRepository.findAllByDeletionRequestedAtBeforeAndDeletionFinalizedAtIsNull(cutoff)

        for (profile in profiles) {
            // PII wipe — incl. the most sensitive home-studio location data
            // (exact coords, address, intercom/floor/entrance access notes,
            // landmark) the privacy layer is built to protect. Leaving these
            // behind contradicted the "PII wipe" intent (GDPR/152-ФЗ retention).
            profile.displayName = "Удалённый мастер"
            profile.bio = null
            profile.avatarUrl = null
            profile.city = ""
            profile.slug = null
            profile.address = null
            profile.shortAddress = null
            profile.landmark = null
            profile.accessNotes = null
            profile.latitude = null
            profile.longitude = null
            profile.geoSource = null
            // fias/kladr are exact-address stable identifiers (same privacy class
            // as the address/coords) — null them too so deletion leaves no
            // address-resolvable key behind (152-ФЗ). Mirrors the explicit
            // address-reset path in MasterProfileService.
            profile.fiasId = null
            profile.kladrId = null
            profile.precisionLevel = com.qleex.masters.enums.PrecisionLevel.NONE
            profile.isActive = false
            profile.deletionFinalizedAt = Instant.now(clock)
            profile.updatedAt = Instant.now(clock)
            masterProfileRepository.save(profile)

            // Delete portfolio photos. Collect S3 keys for batch CDN
            // purge after the storage delete loop — purge limit is 100
            // paths/call which is well above any realistic photo count
            // (UI caps at 20 photos/master).
            val photos = portfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
            val purgePaths = mutableListOf<String>()
            for (photo in photos) {
                try { storageService.deleteObject(photo.url) } catch (_: Exception) { /* log & continue */ }
                purgePaths += "/${photo.url}"
                portfolioPhotoRepository.delete(photo)
            }
            if (purgePaths.isNotEmpty()) {
                runCatching { cdnPurgeClient.purge(purgePaths) }
            }

            auditService.log("MASTER_PROFILE_DELETION_FINALIZED", profile.user.id, "MASTER_PROFILE", profile.id.toString())
        }
    }
}
