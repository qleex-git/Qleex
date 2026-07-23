package com.qleex.masters

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.AddMasterCredentialDto
import com.qleex.masters.dto.MasterCredentialDto
import com.qleex.masters.dto.ReorderCredentialsDto
import com.qleex.masters.dto.UpdateMasterCredentialDto
import com.qleex.masters.entity.MasterCredential
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterCredentialRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.storage.CdnPurgeClient
import com.qleex.storage.MediaUploadPolicy
import com.qleex.storage.S3ImageMagicBytesValidator
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import com.qleex.users.enums.UserStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Master trust-document ("Документы") management: add, update, delete, reorder,
 * list. Mirrors [MasterPortfolioService] — same 20-item cap, same presigned-upload
 * validation (ownership + object-exists + magic-bytes), same S3/CDN purge on delete,
 * and the same public-visibility gate on the read-for-master path. Unlike portfolio it
 * does NOT publish ImageProcessingRequested — see addCredential.
 */
@Service
class MasterCredentialService(
    private val masterCredentialRepository: MasterCredentialRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val storageService: StorageService,
    private val cdnPurgeClient: CdnPurgeClient,
    private val masterProfileService: MasterProfileService,
    private val s3ImageMagicBytesValidator: S3ImageMagicBytesValidator,
    private val auditService: AuditService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    // Defaulted so existing test wiring keeps compiling; Spring injects the
    // configured bean. Mirrors the visibility predicate in MasterCatalogService.
    private val catalogProperties: MasterCatalogProperties = MasterCatalogProperties(),
) {

    @Transactional
    fun addCredential(user: User, dto: AddMasterCredentialDto): MasterCredentialDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        if (masterCredentialRepository.countByMasterId(profile.id!!) >= 20) {
            throw BusinessRuleException("Достигнут лимит документов (максимум 20)")
        }
        if (dto.storageKey != null) {
            MediaUploadPolicy.validateKeyOwnership(dto.storageKey, user.id!!)
            if (!storageService.verifyObjectExists(dto.storageKey)) {
                throw BusinessRuleException("Файл не найден в хранилище — загрузка в S3 могла завершиться с ошибкой")
            }
            // The magic-bytes check here is the SOLE content-safety gate for a credential
            // (unlike portfolio, we do NOT publish ImageProcessingRequested: the shared
            // ImageProcessingHandler resolves rows via MasterPortfolioPhotoRepository, so a
            // credential id would just miss → warn + no-op, and master_credentials has no
            // thumbnail/medium columns to fill anyway). Range-read keeps it cheap.
            s3ImageMagicBytesValidator.validate(dto.storageKey)
        }
        val credential = masterCredentialRepository.save(
            MasterCredential(
                master = profile,
                title = dto.title,
                url = dto.url,
                storageKey = dto.storageKey,
                kind = dto.kind,
                issuer = dto.issuer,
                issuedYear = dto.issuedYear,
                sortOrder = dto.sortOrder,
            ),
        )
        auditCredential("CREDENTIAL_ADDED", user, profile.id!!, credential.id, credential.kind.name, credential.title)
        return MasterCredentialDto.from(credential)
    }

    @Transactional
    fun updateCredential(user: User, credentialId: UUID, dto: UpdateMasterCredentialDto): MasterCredentialDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val credential = masterCredentialRepository.findByIdAndMasterId(credentialId, profile.id!!)
            ?: throw NotFoundException("Документ не найден")
        credential.title = dto.title
        credential.kind = dto.kind
        credential.issuer = dto.issuer
        credential.issuedYear = dto.issuedYear
        credential.updatedAt = Instant.now()
        masterCredentialRepository.save(credential)
        auditCredential("CREDENTIAL_UPDATED", user, profile.id!!, credential.id, credential.kind.name, credential.title)
        return MasterCredentialDto.from(credential)
    }

    @Transactional
    fun deleteCredential(user: User, credentialId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val credential = masterCredentialRepository.findByIdAndMasterId(credentialId, profile.id!!)
            ?: throw NotFoundException("Документ не найден")
        purgeCredentialStorage(credential)
        masterCredentialRepository.delete(credential)
        auditCredential("CREDENTIAL_DELETED", user, profile.id!!, credentialId, credential.kind.name, credential.title)
    }

    @Transactional
    fun reorderCredentials(user: User, dto: ReorderCredentialsDto): List<MasterCredentialDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val credentials = masterCredentialRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
            .associateBy { it.id!! }

        if (dto.credentialIds.toSet().size != dto.credentialIds.size) {
            throw BusinessRuleException("Дублирующиеся ID документов в запросе сортировки")
        }
        // Require the COMPLETE set: a partial list would leave the omitted rows at
        // their old sortOrder, colliding with the reindexed ones (no DB unique on
        // (master_id, sort_order)). The client always sends the full order.
        if (dto.credentialIds.size != credentials.size) {
            throw BusinessRuleException(
                "Передайте полный список документов в новом порядке (${credentials.size}), получено ${dto.credentialIds.size}",
            )
        }
        dto.credentialIds.forEach { id ->
            if (id !in credentials) throw NotFoundException("Документ $id не найден")
        }

        val now = Instant.now()
        dto.credentialIds.forEachIndexed { index, id ->
            val c = credentials[id]!!
            if (c.sortOrder != index) {
                c.sortOrder = index
                c.updatedAt = now
            }
        }
        masterCredentialRepository.saveAll(credentials.values)
        return credentials.values
            .filter { it.moderationStatus != ModerationStatus.REJECTED }
            .sortedBy { it.sortOrder }
            .map { MasterCredentialDto.from(it) }
    }

    /** Owner view — includes REJECTED so the master sees the moderation outcome. */
    fun listForOwner(user: User): List<MasterCredentialDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        return masterCredentialRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
            .map { MasterCredentialDto.from(it) }
    }

    /** Public view — hides REJECTED and 404s for a non-publicly-visible master. */
    fun listForMaster(masterId: UUID): List<MasterCredentialDto> {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        // Gate on the same visibility predicate the profile/slug/slots endpoints use —
        // a deactivated, deletion-pending, or tax-hidden master's documents must not
        // stay browsable by id (mirrors MasterPortfolioService.getPortfolioForMaster).
        if (!profile.isActive ||
            profile.user.status != UserStatus.ACTIVE ||
            (catalogProperties.requireTaxDeclaration && profile.taxStatus == TaxStatus.NOT_SET)
        ) {
            throw NotFoundException("Мастер не найден")
        }
        return masterCredentialRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
            .filter { it.moderationStatus != ModerationStatus.REJECTED }
            .map { MasterCredentialDto.from(it) }
    }

    /**
     * Trust-document mutations are self-service data about the master's own credentials
     * (lower stakes than [ClientBlockService]'s adversarial block), but they feed a public
     * trust badge, so add/update/delete are audited for a moderation/dispute trail. Reorder
     * is cosmetic (positional) → not audited, only its updatedAt is bumped.
     */
    private fun auditCredential(action: String, user: User, masterId: UUID, credentialId: UUID?, kind: String, title: String) {
        auditService.log(
            action = action,
            actorId = user.id,
            entityType = "MASTER_CREDENTIAL",
            entityId = credentialId?.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("masterId" to masterId, "kind" to kind, "title" to title)),
        )
    }

    /**
     * Best-effort S3 cleanup for S3-uploaded documents (original + thumb + medium),
     * then a best-effort CDN purge. Both are non-fatal — stale-cache is not data
     * loss, and a missing object is fine. Mirrors MasterPortfolioService.purgePhotoStorage.
     */
    private fun purgeCredentialStorage(credential: MasterCredential) {
        val storageKey = credential.storageKey ?: return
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
