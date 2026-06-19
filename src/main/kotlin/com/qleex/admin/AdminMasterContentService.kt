package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterPortfolioService
import com.qleex.masters.MasterProfileService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.storage.StorageKeys
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * Admin content moderation that mutates owned media: avatar removal (user + master
 * profile) and portfolio hard-delete. None of these are step-up-gated (routine
 * moderation) but all are audited with a reason and, for master-owned content, the
 * master is notified best-effort with that reason.
 *
 * Avatars are biometric PD (152-ФЗ ст.21) — removal purges the underlying S3
 * object, not just the reference (mirrors AccountDeletionService).
 */
@Service
class AdminMasterContentService(
    private val userRepository: UserRepository,
    private val masterRepository: MasterProfileRepository,
    private val masterProfileService: MasterProfileService,
    private val masterPortfolioService: MasterPortfolioService,
    private val storageService: StorageService,
    private val notificationService: NotificationService,
    private val adminAuditService: AdminAuditService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Remove a user's account avatar (any role). Purges the S3 object. */
    @Transactional
    fun deleteUserAvatar(userId: UUID, reason: String, actor: User, request: HttpServletRequest) {
        val target = userRepository.findById(userId).orElseThrow { NotFoundException("User not found") }
        val url = target.avatarUrl ?: throw BusinessRuleException("У пользователя нет аватара")
        purgeAvatarObject(url, userId)
        target.avatarUrl = null
        userRepository.save(target)
        adminAuditService.logDangerousAction(
            action = "ADMIN_DELETE_AVATAR", actor = actor, request = request,
            entityType = "USER", entityId = userId.toString(), reason = reason,
        )
        // Notification is master-only (telegramMasterChatId). Non-master/client users have a
        // null chat id → the DM is silently skipped; they see the change next time they open the app.
        notifyBestEffort { notificationService.notifyMasterAvatarRemoved(target.telegramMasterChatId, reason) }
    }

    /** Remove a master profile's public avatar. Purges the S3 object + recomputes completeness. */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun deleteMasterAvatar(masterId: UUID, reason: String, actor: User, request: HttpServletRequest) {
        val master = masterRepository.findById(masterId).orElseThrow { NotFoundException("Master profile not found") }
        val url = master.avatarUrl ?: throw BusinessRuleException("У мастера нет аватара")
        purgeAvatarObject(url, master.user.id)
        master.avatarUrl = null
        master.updatedAt = clock.instant()
        masterRepository.save(master)
        masterProfileService.updateCompletenessFor(master)
        adminAuditService.logDangerousAction(
            action = "ADMIN_DELETE_MASTER_AVATAR", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(), reason = reason,
        )
        notifyBestEffort { notificationService.notifyMasterAvatarRemoved(master.user.telegramMasterChatId, reason) }
    }

    /** Hard-delete a master's portfolio photo (S3 + CDN purge in the portfolio service). */
    @Transactional
    fun deletePortfolioPhoto(masterId: UUID, photoId: UUID, reason: String, actor: User, request: HttpServletRequest) {
        val profile = masterPortfolioService.deletePortfolioPhotoAsAdmin(masterId, photoId)
        adminAuditService.logDangerousAction(
            action = "ADMIN_DELETE_PORTFOLIO_PHOTO", actor = actor, request = request,
            entityType = "PORTFOLIO_PHOTO", entityId = photoId.toString(), reason = reason,
        )
        notifyBestEffort { notificationService.notifyMasterPortfolioPhotoRemoved(profile.user.telegramMasterChatId, reason) }
    }

    /**
     * Nudge a master to confirm an unverified contact. Sends a best-effort Telegram
     * prompt with a deep-link to the profile editor (the master verifies there via the
     * existing self-service flow). Audited so the admin action is traceable.
     *
     * No `@Transactional` — this is a single point-in-time read plus an audit event
     * (decoupled via the audit event listener); a surrounding transaction would only
     * add a misleading read-only contract over a side-effecting call.
     */
    fun requestIdentityVerification(
        userId: UUID,
        channel: String,
        reason: String?,
        actor: User,
        request: HttpServletRequest,
    ) {
        val target = userRepository.findById(userId).orElseThrow { NotFoundException("User not found") }
        val label = when (channel.uppercase()) {
            "EMAIL" -> "почту"
            "PHONE" -> "телефон"
            else -> throw BusinessRuleException("Неизвестный канал: $channel")
        }
        adminAuditService.logDangerousAction(
            action = "ADMIN_REQUEST_VERIFICATION", actor = actor, request = request,
            entityType = "USER", entityId = userId.toString(),
            reason = reason?.takeIf { it.isNotBlank() } ?: "verify $channel",
        )
        notifyBestEffort { notificationService.notifyMasterVerifyIdentity(target.telegramMasterChatId, label) }
    }

    /** Best-effort S3 delete of a platform-owned avatar object; never aborts the transaction. */
    private fun purgeAvatarObject(url: String, ownerId: UUID?) {
        StorageKeys.extractKey(url)?.let { key ->
            try {
                storageService.deleteObject(key)
            } catch (e: Exception) {
                // Best-effort: the DB reference is cleared regardless. Log the full exception
                // (stack trace) so an orphaned biometric object can be reconciled out-of-band.
                log.warn("Failed to delete avatar S3 object {} for {}", key, ownerId, e)
            }
        }
    }

    private inline fun notifyBestEffort(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log.warn("admin content-moderation notification failed (non-fatal): {}", e.message)
        }
    }
}
