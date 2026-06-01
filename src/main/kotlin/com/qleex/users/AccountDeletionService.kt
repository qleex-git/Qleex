package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.auth.otp.OtpCodeRepository
import com.qleex.auth.sender.PendingPhoneChangeRepository
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.email.EmailFrequencyCap
import com.qleex.notifications.email.PendingEmailChangeRepository
import com.qleex.notifications.email.SuspiciousActivitySignals
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.notifications.repository.UserNotificationSettingsRepository
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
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
    private val lifecycleEmailService: LifecycleEmailService,
    private val pendingPhoneChangeRepository: PendingPhoneChangeRepository,
    private val pendingEmailChangeRepository: PendingEmailChangeRepository,
    private val suspiciousActivitySignals: SuspiciousActivitySignals,
    private val emailFrequencyCap: EmailFrequencyCap,
    private val otpCodeRepository: OtpCodeRepository,
    private val magicLinkTokenRepository: com.qleex.auth.magiclink.MagicLinkTokenRepository,
    // Stage 5 — three notification-preference tables to purge on
    // finalize (152-ФЗ ст. 21 §1). CASCADE FK fires for
    // user_notification_preferences + user_notification_settings (V71),
    // but soft-delete keeps user row → explicit purge needed.
    private val notificationPreferenceRepository: NotificationPreferenceRepository,
    private val userNotificationSettingsRepository: UserNotificationSettingsRepository,
    private val notificationCategoryOptOutRepository: NotificationCategoryOptOutRepository,
    // F85: route every wall-clock read through Clock for testability and
    // consistency with the rest of the codebase (Batch 11 convention).
    private val clock: java.time.Clock,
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
        if (lastRestored != null && Duration.between(lastRestored, Instant.now(clock)) < Duration.ofHours(24)) {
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
        user.deletionRequestedAt = Instant.now(clock)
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
        user.deletionLastRestoredAt = Instant.now(clock)
        userRepository.save(user)

        auditService.log(
            action = "ACCOUNT_DELETION_CANCELLED",
            actorId = user.id,
            entityType = "USER",
            entityId = user.id.toString(),
        )
    }

    fun finalizeExpiredDeletions() {
        val cutoff = Instant.now(clock).minus(30, ChronoUnit.DAYS)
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

        // Capture provider list BEFORE deletion. Under 152-ФЗ the erasure action
        // itself must be auditable — what was erased, by whom, when. The phone /
        // email values themselves are NOT recorded; only the provider type set,
        // which is sufficient for forensic continuity without re-storing PII.
        val identities = userAuthIdentityRepository.findAllByUserId(user.id!!)
        val erasedProviders = identities
            .map { it.provider.name }
            .toSortedSet()
            .joinToString(",")

        // Capture the verified email BEFORE deleting identities so we can send the
        // "account-deleted" confirmation. 152-ФЗ ст.21 obligates the operator to notify
        // the subject; without this snapshot the email row would be gone by line 150 and
        // we'd lose the only channel.
        val emailForFarewell = identities.firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }?.providerUserId
        val localeForFarewell = user.preferredLanguage.toLocale()
        val requestedAtForFarewell = user.deletionRequestedAt

        // Stage 3 review (security MEDIUM) — capture identifier list BEFORE
        // identity deletion so we can purge the corresponding OtpCode rows.
        // OtpCode is keyed by `identifier` (phone E.164 / email string), not
        // user_id; without explicit purge the rows live up to 7 days until
        // the TTL reaper picks them up — violates ст. 21 §1 immediate-erasure.
        val otpIdentifiers = identities
            .filter { it.provider == AuthProvider.PHONE || it.provider == AuthProvider.EMAIL }
            .map { it.providerUserId }
            .toSet()

        userAuthIdentityRepository.deleteAllByUserId(user.id!!)

        // V69 — pending_phone_changes holds old_phone + new_phone in E.164
        // (PII). The `ON DELETE CASCADE` FK on user_id doesn't fire because
        // finalisation soft-deletes the user (status=DELETED, row kept for
        // forensic continuity per F77 / 152-ФЗ ст.5 §7 audit retention).
        // Explicit purge required to honour ст.21 §1 erasure obligation.
        // No-op when the user never used the management surface (typical case).
        pendingPhoneChangeRepository.deleteAllByUserId(user.id!!)
        // V49 — pending_email_changes carries old_email + new_email (PII).
        // Same CASCADE-doesn't-fire reasoning as the phone purge above.
        // Stage 3 review H1 closure — previously this table survived account
        // deletion indefinitely, a 152-ФЗ ст.21 §1 violation that mirrored
        // the phone gap I had already fixed.
        pendingEmailChangeRepository.deleteAllByUserId(user.id!!)
        // Stage 5 — three notification-preference tables. CASCADE FK
        // fires on hard-delete but soft-delete leaves the user row → these
        // rows would survive forever otherwise. Same 152-ФЗ ст.21 §1
        // reasoning as the pending-* purges above.
        notificationPreferenceRepository.deleteAllByUserId(user.id!!)
        userNotificationSettingsRepository.deleteAllByUserId(user.id!!)
        notificationCategoryOptOutRepository.deleteAllByUserId(user.id!!)
        // Stage 3 review H2 — wipe transient security signal markers in
        // Redis. `last_device_change` self-expires within 1h but
        // `signin_geo` carries a 30-day TTL; explicit cleanup avoids
        // inheriting a previous user's geo-cluster on any future
        // same-UUID reuse (collision is astronomical but the gap is a
        // cheap one-call delete).
        //
        // Defence-in-depth try/catch — the collaborators (SuspiciousActivitySignals,
        // EmailFrequencyCap) already catch Redis exceptions internally, but
        // 152-ФЗ ст. 21 §1 erasure obligation must hold even if a future
        // refactor removes the internal catch. The DB-side purges (above) are
        // load-bearing; Redis cleanup is best-effort and must not block the
        // user-row status flip.
        try {
            suspiciousActivitySignals.clearAllForUser(user.id!!)
        } catch (e: Exception) {
            log.warn("Redis cleanup (suspicious-signals) failed for userId={}: {}", user.id, e.message)
        }
        // Stage 3 review (security MEDIUM, current commit) — same posture for
        // EmailFrequencyCap's per-user ZSET (7d TTL of delivery timestamps,
        // PII-adjacent). Separate class from SuspiciousActivitySignals because
        // the email-pipeline frequency cap is owned by a different module;
        // both are best-effort Redis deletes.
        try {
            emailFrequencyCap.clearUser(user.id!!)
        } catch (e: Exception) {
            log.warn("Redis cleanup (email-frequency) failed for userId={}: {}", user.id, e.message)
        }
        // Stage 3 review (security MEDIUM, current commit) — OtpCode rows
        // keyed by identifier (phone E.164 / email string). The TTL reaper
        // takes up to 7 days to purge; ст. 21 §1 wants immediate. No-op if
        // the user never had a phone/email identity (e.g. Telegram-only).
        if (otpIdentifiers.isNotEmpty()) {
            otpCodeRepository.deleteByIdentifierIn(otpIdentifiers)
            // V74 magic_link_tokens are keyed by email string (no user_id FK), so
            // they don't CASCADE on the soft-delete either. Same ст.21 §1 immediate-
            // erasure obligation as otp_codes — the 10-min cleanup sweep is too slow.
            magicLinkTokenRepository.deleteByIdentifierIn(otpIdentifiers)
        }

        // F77 (152-ФЗ biometric data): clear avatar reference AND remove the
        // underlying S3 object if it lives under our storage namespace. A face
        // photo linked from the User row is biometric data and must be purged
        // along with the row's PII fields.
        user.avatarUrl?.let { url ->
            extractStorageKey(url)?.let { key ->
                try {
                    storageService.deleteObject(key)
                } catch (e: Exception) {
                    log.warn("Failed to delete avatar S3 object {} for user {}: {}", key, user.id, e.message)
                }
            }
            user.avatarUrl = null
        }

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
        user.deletionFinalizedAt = Instant.now(clock)
        userRepository.save(user)

        // 152-ФЗ ст.21 §1 obligates the operator to notify the data subject of erasure.
        // Fired AFTER the row is committed (the email being a follow-on of a completed
        // deletion is the correct ordering — if email fails the user is still legitimately
        // deleted and ops sees the warning log). Best-effort: no rollback on send failure.
        if (emailForFarewell != null) {
            try {
                lifecycleEmailService.sendAccountDeleted(
                    to = emailForFarewell,
                    locale = localeForFarewell,
                    requestedAt = requestedAtForFarewell ?: user.deletionFinalizedAt!!,
                    deletedAt = user.deletionFinalizedAt!!,
                )
            } catch (e: Exception) {
                log.warn("Failed to send account-deletion-confirmed email for userId={}: {}", user.id, e.message)
            }
        }

        auditService.log(
            action = "ACCOUNT_DELETION_FINALIZED",
            actorId = null,
            entityType = "USER",
            entityId = user.id.toString(),
            metadata = """{"erasedProviders":"$erasedProviders"}""",
        )

        log.info("Finalized account deletion for user {}", user.id)
    }

    /**
     * Returns the platform S3 key for [url] if [url] points at our own bucket;
     * null otherwise (CDN-only URLs, social-login avatars, malformed URLs).
     * Avoids deleting third-party objects the platform never owned.
     */
    private fun extractStorageKey(url: String): String? {
        // Platform avatars are stored under the same bucket as portfolio media.
        // The full URL form is `https://<host>/<bucket>/<key>` for Yandex Object
        // Storage, or `<scheme>://<cdn>/<key>` for the CDN; either way the key
        // begins with a known namespace prefix.
        val knownPrefixes = listOf("avatars/", "portfolio/")
        for (prefix in knownPrefixes) {
            val idx = url.indexOf("/$prefix")
            if (idx >= 0) return url.substring(idx + 1)
        }
        return null
    }
}
