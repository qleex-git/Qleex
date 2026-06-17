package com.qleex.masters

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.ImageProcessingData
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.dto.AddPortfolioPhotoDto
import com.qleex.masters.dto.PortfolioPhotoDto
import com.qleex.masters.dto.UpdatePortfolioPhotoDto
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.storage.CdnPurgeClient
import com.qleex.storage.S3ImageMagicBytesValidator
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import com.qleex.users.enums.UserStatus
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Master portfolio photo management: add, update, delete, list.
 *
 * Delegates completeness recalculation back to [MasterProfileService].
 */
@Service
class MasterPortfolioService(
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val outboxService: OutboxService,
    private val storageService: StorageService,
    private val cdnPurgeClient: CdnPurgeClient,
    private val masterProfileService: MasterProfileService,
    // M11 — magic-bytes validator at attach time. Closes the window between
    // a presigned PUT (Content-Type checked, bytes not) and the async
    // ImageProcessingHandler (full bytes downloaded + checked). Without
    // this, a polyglot file is publicly visible for the duration of one
    // outbox tick.
    private val s3ImageMagicBytesValidator: S3ImageMagicBytesValidator,
    // Defaulted so existing test wiring keeps compiling; Spring injects the
    // configured bean. Mirrors the visibility predicate in MasterCatalogService.
    private val catalogProperties: MasterCatalogProperties = MasterCatalogProperties(),
) {

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun addPortfolioPhoto(user: User, dto: AddPortfolioPhotoDto): PortfolioPhotoDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        if (masterPortfolioPhotoRepository.countByMasterId(profile.id!!) >= 20) {
            throw BusinessRuleException("Достигнут лимит фото портфолио (максимум 20)")
        }
        if (dto.storageKey != null) {
            com.qleex.storage.MediaUploadPolicy.validateKeyOwnership(dto.storageKey, user.id!!)
            if (!storageService.verifyObjectExists(dto.storageKey)) {
                throw BusinessRuleException("Файл не найден в хранилище — загрузка в S3 могла завершиться с ошибкой")
            }
            // M11 — validate the magic bytes BEFORE attaching the storage key
            // to the master's public portfolio. The async ImageProcessingHandler
            // does a deeper full-bytes check, but that runs on the next outbox
            // tick — until then a polyglot file (e.g. SVG-as-JPEG) would be
            // publicly visible. Range read keeps the validator cost bounded
            // even on the slow path.
            s3ImageMagicBytesValidator.validate(dto.storageKey)
        }
        val linkedService = if (dto.serviceId != null) {
            val svc = masterServiceRepository.findByIdAndMasterId(dto.serviceId, profile.id!!)
                ?: throw NotFoundException("Услуга не найдена")
            if (!svc.isActive) throw BusinessRuleException("Невозможно привязать к неактивной услуге")
            svc
        } else {
            null
        }
        val photo = masterPortfolioPhotoRepository.save(
            MasterPortfolioPhoto(
                master = profile,
                url = dto.url,
                storageKey = dto.storageKey,
                sortOrder = dto.sortOrder,
                service = linkedService,
            )
        )
        if (dto.storageKey != null) {
            outboxService.publish(
                DomainEvent.ImageProcessingRequested(
                    aggregateId = photo.id!!,
                    data = ImageProcessingData(
                        photoId = photo.id!!,
                        storageKey = dto.storageKey,
                        masterId = profile.id!!,
                    )
                )
            )
        }
        masterProfileService.updateCompletenessFor(profile)
        return PortfolioPhotoDto.from(photo)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun updatePortfolioPhoto(user: User, photoId: UUID, dto: UpdatePortfolioPhotoDto): PortfolioPhotoDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val photo = masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Фото не найдено")
        if (dto.serviceId != null) {
            val svc = masterServiceRepository.findByIdAndMasterId(dto.serviceId, profile.id!!)
                ?: throw NotFoundException("Услуга не найдена")
            if (!svc.isActive) throw BusinessRuleException("Невозможно привязать к неактивной услуге")
            photo.service = svc
        } else {
            photo.service = null
        }
        masterPortfolioPhotoRepository.save(photo)
        return PortfolioPhotoDto.from(photo)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun reorderPortfolio(user: User, dto: com.qleex.masters.dto.ReorderPortfolioDto): List<PortfolioPhotoDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val photos = masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
            .associateBy { it.id!! }

        if (dto.photoIds.toSet().size != dto.photoIds.size) {
            throw BusinessRuleException("Дублирующиеся ID фото в запросе сортировки")
        }
        // Require the COMPLETE set: a partial list would leave the omitted photos
        // at their old sortOrder, colliding with the reindexed ones (no DB unique
        // on (master_id, sort_order)). The client always sends the full order.
        if (dto.photoIds.size != photos.size) {
            throw BusinessRuleException(
                "Передайте полный список фото в новом порядке (${photos.size}), получено ${dto.photoIds.size}",
            )
        }
        dto.photoIds.forEach { id ->
            if (id !in photos) throw NotFoundException("Фото $id не найдено")
        }

        dto.photoIds.forEachIndexed { index, id ->
            photos[id]!!.sortOrder = index
        }
        masterPortfolioPhotoRepository.saveAll(photos.values)
        return photos.values
            .filter { it.moderationStatus != ModerationStatus.REJECTED }
            .sortedBy { it.sortOrder }
            .map { PortfolioPhotoDto.from(it) }
    }

    fun getPortfolioForMaster(masterId: UUID, serviceId: UUID?): List<PortfolioPhotoDto> {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        // Gate on the same visibility predicate the profile/slug/slots endpoints use —
        // a deactivated, deletion-pending, or tax-hidden master's photos must not stay
        // browsable by id (was an isolation gap vs MasterCatalogService.isMasterPubliclyVisible).
        if (!profile.isActive ||
            profile.user.status != UserStatus.ACTIVE ||
            (catalogProperties.requireTaxDeclaration && profile.taxStatus == TaxStatus.NOT_SET)
        ) {
            throw NotFoundException("Мастер не найден")
        }
        val photos = if (serviceId != null) {
            masterPortfolioPhotoRepository.findAllByMasterIdAndServiceIdOrderBySortOrderAsc(profile.id!!, serviceId)
        } else {
            masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
        }
        return photos
            .filter { it.moderationStatus != ModerationStatus.REJECTED }
            .map { PortfolioPhotoDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun deletePortfolioPhoto(user: User, photoId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val photo = masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Фото не найдено")
        purgePhotoStorage(photo)
        masterPortfolioPhotoRepository.delete(photo)
        masterProfileService.updateCompletenessFor(profile)
    }

    /**
     * Admin variant — hard-delete any master's photo without the ownership check.
     * Same S3/CDN purge as the self-service path. Audit + master notification are
     * the caller's responsibility (admin layer); returns the owning profile so the
     * caller can target the notification.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun deletePortfolioPhotoAsAdmin(masterId: UUID, photoId: UUID): MasterProfile {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        val photo = masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Фото не найдено")
        purgePhotoStorage(photo)
        masterPortfolioPhotoRepository.delete(photo)
        masterProfileService.updateCompletenessFor(profile)
        return profile
    }

    /**
     * Best-effort S3 cleanup for S3-uploaded photos (original + thumb + medium),
     * then a best-effort CDN purge. Both are non-fatal — stale-cache is not data
     * loss, and a missing object is fine.
     */
    private fun purgePhotoStorage(photo: MasterPortfolioPhoto) {
        val storageKey = photo.storageKey ?: return
        val keyParts = PortfolioKeyParts.parse(storageKey)
        runCatching {
            storageService.deleteObject(storageKey)
            storageService.deleteObject(keyParts.thumbKey)
            storageService.deleteObject(keyParts.mediumKey)
        }
        runCatching {
            cdnPurgeClient.purge(listOf("/$storageKey", "/${keyParts.thumbKey}", "/${keyParts.mediumKey}"))
        }
    }
}
