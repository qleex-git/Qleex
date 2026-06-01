package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AccountDeletionServiceTest {

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var storageService: StorageService

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService

    @Mock lateinit var deviceTrustService: DeviceTrustService

    @Mock lateinit var pendingPhoneChangeRepository: com.qleex.auth.sender.PendingPhoneChangeRepository

    @Mock lateinit var pendingEmailChangeRepository: com.qleex.notifications.email.PendingEmailChangeRepository

    @Mock lateinit var suspiciousActivitySignals: com.qleex.notifications.email.SuspiciousActivitySignals

    @Mock lateinit var emailFrequencyCap: com.qleex.notifications.email.EmailFrequencyCap

    @Mock lateinit var otpCodeRepository: com.qleex.auth.otp.OtpCodeRepository

    @Mock lateinit var magicLinkTokenRepository: com.qleex.auth.magiclink.MagicLinkTokenRepository

    private lateinit var service: AccountDeletionService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    @BeforeEach
    fun setUp() {
        service = AccountDeletionService(
            userRepository,
            userAuthIdentityRepository,
            refreshTokenRepository,
            bookingRepository,
            masterProfileRepository,
            masterPortfolioPhotoRepository,
            storageService,
            notificationService,
            auditService,
            savedPaymentMethodService,
            deviceTrustService,
            org.mockito.kotlin.mock(), // LifecycleEmailService
            pendingPhoneChangeRepository,
            pendingEmailChangeRepository,
            suspiciousActivitySignals,
            emailFrequencyCap,
            otpCodeRepository,
            magicLinkTokenRepository,
            // Stage 5 — notification-pref repos for finalize purge.
            org.mockito.kotlin.mock(), // NotificationPreferenceRepository
            org.mockito.kotlin.mock(), // UserNotificationSettingsRepository
            org.mockito.kotlin.mock(), // NotificationCategoryOptOutRepository
            java.time.Clock.systemUTC(),
        )
    }

    private fun activeBookingStatuses() = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)

    private fun testMasterProfile(user: User): MasterProfile {
        val profile = MasterProfile(user = user, displayName = "Master", city = "Moscow")
        val idField = profile.javaClass.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(profile, masterId)
        return profile
    }

    // ---- requestDeletion ----

    @Test
    fun `requestDeletion happy path — status set to PENDING_DELETION, tokens revoked, audit, notification`() {
        val user = testUser(id = userId, role = Role.CLIENT)
        whenever(bookingRepository.existsByClientIdAndStatusIn(userId, activeBookingStatuses())).thenReturn(false)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(userRepository.save(any())).thenReturn(user)

        service.requestDeletion(user)

        assertEquals(UserStatus.PENDING_DELETION, user.status)
        assertNotNull(user.deletionRequestedAt)
        assertEquals("ACTIVE", user.deletionPreviousStatus)
        verify(refreshTokenRepository).deleteAllByUserId(userId)
        verify(auditService).log(eq("ACCOUNT_DELETION_REQUESTED"), eq(userId), eq("USER"), eq(userId.toString()), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(notificationService).sendAccountDeletionWarning(user)
    }

    @Test
    fun `requestDeletion is idempotent — repeated call returns without changes`() {
        val user = testUser(id = userId, role = Role.CLIENT, status = UserStatus.PENDING_DELETION)
        val originalRequestedAt = Instant.now().minus(5, ChronoUnit.DAYS)
        user.deletionRequestedAt = originalRequestedAt

        service.requestDeletion(user)

        // No further interactions
        verifyNoInteractions(refreshTokenRepository, userRepository, auditService, notificationService)
        assertEquals(UserStatus.PENDING_DELETION, user.status)
        assertEquals(originalRequestedAt, user.deletionRequestedAt)
    }

    @Test
    fun `requestDeletion on DELETED user throws BusinessRuleException`() {
        val user = testUser(id = userId, status = UserStatus.DELETED)

        assertThrows<BusinessRuleException> {
            service.requestDeletion(user)
        }
        verifyNoInteractions(refreshTokenRepository, userRepository)
    }

    @Test
    fun `requestDeletion within 24h cooldown after restore throws BusinessRuleException`() {
        val user = testUser(id = userId, role = Role.CLIENT)
        user.deletionLastRestoredAt = Instant.now().minus(1, ChronoUnit.HOURS)

        assertThrows<BusinessRuleException> {
            service.requestDeletion(user)
        }
        verifyNoInteractions(refreshTokenRepository, userRepository)
    }

    @Test
    fun `requestDeletion blocked by active client booking throws BusinessRuleException`() {
        val user = testUser(id = userId, role = Role.CLIENT)
        whenever(bookingRepository.existsByClientIdAndStatusIn(userId, activeBookingStatuses())).thenReturn(true)

        assertThrows<BusinessRuleException> {
            service.requestDeletion(user)
        }
        verifyNoInteractions(refreshTokenRepository, userRepository)
    }

    @Test
    fun `requestDeletion blocked by active master booking throws BusinessRuleException`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(bookingRepository.existsByClientIdAndStatusIn(userId, activeBookingStatuses())).thenReturn(false)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(bookingRepository.existsByMasterIdAndStatusIn(masterId, activeBookingStatuses())).thenReturn(true)

        assertThrows<BusinessRuleException> {
            service.requestDeletion(user)
        }
        verifyNoInteractions(refreshTokenRepository, userRepository)
    }

    // ---- restoreAccount ----

    @Test
    fun `restoreAccount happy path — status restored to ACTIVE, audit logged`() {
        val user = testUser(id = userId, status = UserStatus.PENDING_DELETION)
        user.deletionPreviousStatus = "ACTIVE"
        user.deletionRequestedAt = Instant.now().minus(5, ChronoUnit.DAYS)
        whenever(userRepository.save(any())).thenReturn(user)

        service.restoreAccount(user)

        assertEquals(UserStatus.ACTIVE, user.status)
        assertNull(user.deletionRequestedAt)
        assertNotNull(user.deletionLastRestoredAt)
        verify(auditService).log(eq("ACCOUNT_DELETION_CANCELLED"), eq(userId), eq("USER"), eq(userId.toString()), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `restoreAccount with previous SUSPENDED restores to SUSPENDED`() {
        val user = testUser(id = userId, status = UserStatus.PENDING_DELETION)
        user.deletionPreviousStatus = "SUSPENDED"
        whenever(userRepository.save(any())).thenReturn(user)

        service.restoreAccount(user)

        assertEquals(UserStatus.SUSPENDED, user.status)
    }

    @Test
    fun `restoreAccount with previous BANNED throws BusinessRuleException`() {
        val user = testUser(id = userId, status = UserStatus.PENDING_DELETION)
        user.deletionPreviousStatus = "BANNED"

        assertThrows<BusinessRuleException> {
            service.restoreAccount(user)
        }
        verifyNoInteractions(userRepository)
    }

    @Test
    fun `restoreAccount when status is not PENDING_DELETION throws BusinessRuleException`() {
        val user = testUser(id = userId, status = UserStatus.ACTIVE)

        assertThrows<BusinessRuleException> {
            service.restoreAccount(user)
        }
        verifyNoInteractions(userRepository)
    }

    // ---- finalizeExpiredDeletions ----

    @Test
    fun `finalizeExpiredDeletions — identities deleted, PII cleared, portfolio deleted, status DELETED`() {
        val user = testUser(id = userId, status = UserStatus.PENDING_DELETION)
        user.deletionRequestedAt = Instant.now().minus(31, ChronoUnit.DAYS)

        val profile = testMasterProfile(user)
        val photo = MasterPortfolioPhoto(master = profile, url = "http://example.com/photo.jpg", storageKey = "photos/test.jpg")

        whenever(userRepository.findExpiredPendingDeletion(any(), any<Pageable>()))
            .thenReturn(PageImpl(listOf(user)))
            .thenReturn(PageImpl(emptyList()))
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(listOf(photo))
        whenever(userRepository.save(any())).thenReturn(user)
        whenever(masterProfileRepository.save(any())).thenReturn(profile)

        service.finalizeExpiredDeletions()

        verify(userAuthIdentityRepository).deleteAllByUserId(userId)
        // Stage 3 — 152-ФЗ erasure obligation for pending_phone_changes PII
        // (old_phone + new_phone). CASCADE FK doesn't fire because the user
        // row is soft-deleted (status=DELETED, kept for forensic retention).
        verify(pendingPhoneChangeRepository).deleteAllByUserId(userId)
        // Stage 3 review C — same obligation for pending_email_changes PII
        // (old_email + new_email). Closes the parallel email-side gap.
        verify(pendingEmailChangeRepository).deleteAllByUserId(userId)
        // Stage 3 review H2 — wipe Redis suspicious-signal markers so a
        // future UUID reuse cannot inherit the deleted user's geo-cluster.
        verify(suspiciousActivitySignals).clearAllForUser(userId)
        // Stage 3 review current — also clear EmailFrequencyCap ZSET +
        // any phone/email OTP rows. Both are best-effort; test asserts
        // the calls fire (no-op for users with no phone/email is acceptable).
        verify(emailFrequencyCap).clearUser(userId)
        // No phone/email identities in this test — otpCodeRepository should
        // be called only when there's something to purge.
        verify(otpCodeRepository, never()).deleteByIdentifierIn(any())
        // V74 magic-link tokens share the same identifier-keyed purge path — no
        // phone/email identity here, so no purge fires either.
        verify(magicLinkTokenRepository, never()).deleteByIdentifierIn(any())
        assertNull(user.name)
        assertNull(user.telegramClientChatId)
        assertNull(user.telegramMasterChatId)
        assertNull(profile.bio)
        assertFalse(profile.isActive)
        verify(storageService).deleteObject("photos/test.jpg")
        verify(masterPortfolioPhotoRepository).delete(photo)
        assertEquals(UserStatus.DELETED, user.status)
        assertNotNull(user.deletionFinalizedAt)
        verify(auditService).log(eq("ACCOUNT_DELETION_FINALIZED"), isNull(), eq("USER"), eq(userId.toString()), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `finalize completes when Redis cleanup throws — best-effort contract preserved`() {
        // Stage 3 review (code MEDIUM, current commit) — pin the invariant
        // that a Redis exception inside `clearAllForUser` / `clearUser`
        // does NOT crash finalize. If a future refactor moves the try/catch
        // out of those methods, this test would catch it before users get
        // half-deleted accounts (PII purged, status not flipped, S3 avatar
        // orphaned). Asserts the call still completed end-to-end.
        val user = testUser(id = userId, status = UserStatus.PENDING_DELETION)
        user.deletionRequestedAt = Instant.now().minus(31, ChronoUnit.DAYS)

        whenever(userRepository.findExpiredPendingDeletion(any(), any<Pageable>()))
            .thenReturn(PageImpl(listOf(user)))
            .thenReturn(PageImpl(emptyList()))
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(userRepository.save(any())).thenReturn(user)
        // Both Redis-facing methods throw — production code MUST swallow.
        whenever(suspiciousActivitySignals.clearAllForUser(userId))
            .thenThrow(RuntimeException("Redis down"))
        whenever(emailFrequencyCap.clearUser(userId))
            .thenThrow(RuntimeException("Redis down"))

        // Should NOT throw — the best-effort contract inside the two
        // collaborators absorbs the exception; finalize proceeds.
        service.finalizeExpiredDeletions()

        // User row still reaches the DELETED state — full erasure achieved
        // on the DB side even when Redis is unreachable.
        assertEquals(UserStatus.DELETED, user.status)
        assertNotNull(user.deletionFinalizedAt)
    }
}
