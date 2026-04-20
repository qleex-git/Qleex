package com.qleex.admin

import com.qleex.admin.dto.FeaturedMasterDto
import com.qleex.admin.dto.ModeratePortfolioDto
import com.qleex.admin.dto.ToggleFeaturedDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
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
}
