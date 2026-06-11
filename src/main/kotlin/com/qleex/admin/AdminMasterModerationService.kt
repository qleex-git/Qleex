package com.qleex.admin

import com.qleex.admin.dto.FeaturedMasterDto
import com.qleex.admin.dto.ModeratePortfolioDto
import com.qleex.admin.dto.ToggleFeaturedDto
import com.qleex.admin.dto.VerifyAddressAction
import com.qleex.admin.dto.VerifyAddressDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

@Service
class AdminMasterModerationService(
    private val masterRepository: MasterProfileRepository,
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val adminAuditService: AdminAuditService,
    private val clock: Clock,
) {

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
}
