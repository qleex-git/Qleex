package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.bot.NotificationService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.MasterPortfolioService
import com.qleex.masters.MasterProfileService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminMasterContentServiceTest {

    private val userRepository: UserRepository = mock()
    private val masterRepository: MasterProfileRepository = mock()
    private val masterProfileService: MasterProfileService = mock()
    private val masterPortfolioService: MasterPortfolioService = mock()
    private val storageService: StorageService = mock()
    private val notificationService: NotificationService = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val clock = Clock.fixed(Instant.parse("2026-06-17T12:00:00Z"), ZoneOffset.UTC)
    private val request: HttpServletRequest = mock()

    private val service = AdminMasterContentService(
        userRepository, masterRepository, masterProfileService, masterPortfolioService,
        storageService, notificationService, adminAuditService, clock,
    )

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val actor = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.ADMIN)

    @Test
    fun `deleteMasterAvatar purges S3, clears url, audits and notifies`() {
        val master = MasterTestFixtures.masterProfile(user = testUser(id = userId, role = Role.MASTER), id = masterId).apply {
            avatarUrl = "https://cdn.qleex.com/avatars/$userId/abc.jpg"
            user.telegramMasterChatId = 555L
        }
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))

        service.deleteMasterAvatar(masterId, "stock photo of a celebrity", actor, request)

        verify(storageService).deleteObject(eq("avatars/$userId/abc.jpg"))
        assertNull(master.avatarUrl)
        verify(masterProfileService).updateCompletenessFor(eq(master))
        verify(adminAuditService).logDangerousAction(
            eq("ADMIN_DELETE_MASTER_AVATAR"), eq(actor), eq(request),
            eq("MASTER_PROFILE"), eq(masterId.toString()), eq("stock photo of a celebrity"), anyOrNull(), anyOrNull(),
        )
        verify(notificationService).notifyMasterAvatarRemoved(eq(555L), eq("stock photo of a celebrity"))
    }

    @Test
    fun `deleteUserAvatar with no avatar throws and never touches storage`() {
        val user = testUser(id = userId, role = Role.CLIENT).apply { avatarUrl = null }
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        assertThrows<BusinessRuleException> {
            service.deleteUserAvatar(userId, "inappropriate", actor, request)
        }
        verify(storageService, never()).deleteObject(any())
    }

    @Test
    fun `requestIdentityVerification audits and nudges the master for a valid channel`() {
        val user = testUser(id = userId, role = Role.MASTER).apply { telegramMasterChatId = 888L }
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        service.requestIdentityVerification(userId, "EMAIL", null, actor, request)

        verify(adminAuditService).logDangerousAction(
            eq("ADMIN_REQUEST_VERIFICATION"), eq(actor), eq(request),
            eq("USER"), eq(userId.toString()), eq("verify EMAIL"), anyOrNull(), anyOrNull(),
        )
        verify(notificationService).notifyMasterVerifyIdentity(eq(888L), eq("почту"))
    }

    @Test
    fun `requestIdentityVerification records the operator-supplied reason on the audit row`() {
        val user = testUser(id = userId, role = Role.MASTER).apply { telegramMasterChatId = 888L }
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        service.requestIdentityVerification(userId, "PHONE", "клиент пожаловался на неверный номер", actor, request)

        verify(adminAuditService).logDangerousAction(
            eq("ADMIN_REQUEST_VERIFICATION"), eq(actor), eq(request),
            eq("USER"), eq(userId.toString()), eq("клиент пожаловался на неверный номер"), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `requestIdentityVerification rejects an unknown channel without auditing or notifying`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        assertThrows<BusinessRuleException> {
            service.requestIdentityVerification(userId, "TELEGRAM", null, actor, request)
        }
        verify(adminAuditService, never()).logDangerousAction(any(), any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())
        verify(notificationService, never()).notifyMasterVerifyIdentity(any(), any())
    }

    @Test
    fun `deletePortfolioPhoto delegates to portfolio service, audits and notifies the master`() {
        val photoId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
        val master = MasterTestFixtures.masterProfile(user = testUser(id = userId, role = Role.MASTER), id = masterId).apply {
            user.telegramMasterChatId = 777L
        }
        whenever(masterPortfolioService.deletePortfolioPhotoAsAdmin(eq(masterId), eq(photoId))).thenReturn(master)

        service.deletePortfolioPhoto(masterId, photoId, "watermarked image", actor, request)

        verify(masterPortfolioService).deletePortfolioPhotoAsAdmin(eq(masterId), eq(photoId))
        verify(adminAuditService).logDangerousAction(
            eq("ADMIN_DELETE_PORTFOLIO_PHOTO"), eq(actor), eq(request),
            eq("PORTFOLIO_PHOTO"), eq(photoId.toString()), eq("watermarked image"), anyOrNull(), anyOrNull(),
        )
        verify(notificationService).notifyMasterPortfolioPhotoRemoved(eq(777L), eq("watermarked image"))
    }
}
