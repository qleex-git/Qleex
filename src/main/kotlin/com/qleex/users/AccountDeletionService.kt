package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class AccountDeletionService(
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val storageService: StorageService,
    private val notificationService: NotificationService,
    private val auditService: AuditService,
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val deviceTrustService: DeviceTrustService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val activeBookingStatuses = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)

    @Transactional
    fun requestDeletion(user: User) {
        when (user.status) {
            UserStatus.PENDING_DELETION -> return // idempotent
            UserStatus.DELETED -> throw BusinessRuleException("Аккаунт уже удалён")
            else -> Unit
        }

        val lastRestored = user.deletionLastRestoredAt
        if (lastRestored != null && Duration.between(lastRestored, Instant.now()) < Duration.ofHours(24)) {
            throw BusinessRuleException("Повторный запрос удаления доступен через 24 часа после восстановления")
        }

        if (bookingRepository.existsByClientIdAndStatusIn(user.id!!, activeBookingStatuses)) {
            throw BusinessRuleException("Невозможно удалить аккаунт с активными записями как клиент")
        }

        masterProfileRepository.findByUserId(user.id!!)?.let { profile ->
            if (bookingRepository.existsByMasterIdAndStatusIn(profile.id!!, activeBookingStatuses)) {
                throw BusinessRuleException("Невозможно удалить аккаунт с активными записями как мастер")
            }
        }

        refreshTokenRepository.deleteAllByUserId(user.id!!)

        user.deletionPreviousStatus = user.status.name
        user.status = UserStatus.PENDING_DELETION
        user.deletionRequestedAt = Instant.now()
        userRepository.save(user)

        auditService.log(
            action = "ACCOUNT_DELETION_REQUESTED",
            actorId = user.id,
            entityType = "USER",
            entityId = user.id.toString(),
        )

        try {
            notificationService.sendAccountDeletionWarning(user)
        } catch (e: Exception) {
            log.warn("Failed to send deletion warning to user {}: {}", user.id, e.message)
        }
    }

    @Transactional
    fun restoreAccount(user: User) {
        if (user.status != UserStatus.PENDING_DELETION) {
            throw BusinessRuleException("Аккаунт не находится в статусе ожидания удаления")
        }

        val previousStatus = user.deletionPreviousStatus?.let {
            runCatching { UserStatus.valueOf(it) }.getOrNull()
        } ?: UserStatus.ACTIVE

        if (previousStatus == UserStatus.BANNED) {
            throw BusinessRuleException("Аккаунт был заблокирован — обратитесь в службу поддержки")
        }

        user.status = previousStatus
        user.deletionRequestedAt = null
        user.deletionLastRestoredAt = Instant.now()
        userRepository.save(user)

        auditService.log(
            action = "ACCOUNT_DELETION_CANCELLED",
            actorId = user.id,
            entityType = "USER",
            entityId = user.id.toString(),
        )
    }

    fun finalizeExpiredDeletions() {
        val cutoff = Instant.now().minus(30, ChronoUnit.DAYS)
        var page = 0
        while (true) {
            val batch = userRepository.findExpiredPendingDeletion(cutoff, PageRequest.of(page, 500))
            if (batch.isEmpty) break
            batch.forEach { user ->
                try {
                    finalizeOne(user)
                } catch (e: Exception) {
                    log.error("Failed to finalize deletion for user {}: {}", user.id, e.message, e)
                }
            }
            if (!batch.hasNext()) break
            page++
        }
    }

    @Transactional
    fun finalizeOne(user: User) {
        savedPaymentMethodService.deactivateAllForAccountDeletion(user.id!!)
        deviceTrustService.revokeAllForAccountDeletion(user.id!!)

        userAuthIdentityRepository.deleteAllByUserId(user.id!!)

        user.name = null
        user.telegramClientChatId = null
        user.telegramMasterChatId = null

        masterProfileRepository.findByUserId(user.id!!)?.let { profile ->
            profile.bio = null
            profile.isActive = false
            masterProfileRepository.save(profile)

            masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!).forEach { photo ->
                photo.storageKey?.let { key ->
                    try {
                        storageService.deleteObject(key)
                    } catch (e: Exception) {
                        log.warn("Failed to delete S3 object {} for user {}: {}", key, user.id, e.message)
                    }
                }
                masterPortfolioPhotoRepository.delete(photo)
            }
        }

        user.status = UserStatus.DELETED
        user.deletionFinalizedAt = Instant.now()
        userRepository.save(user)

        auditService.log(
            action = "ACCOUNT_DELETION_FINALIZED",
            actorId = null,
            entityType = "USER",
            entityId = user.id.toString(),
        )

        log.info("Finalized account deletion for user {}", user.id)
    }
}
