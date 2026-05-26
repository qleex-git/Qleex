package com.qleex.users

import com.qleex.audit.AuditRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.favorites.FavoriteRepository
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.*
import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.payments.payout.repository.PayoutRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.support.entity.SupportTicket
import com.qleex.support.entity.TicketReply
import com.qleex.support.enums.TicketType
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.support.repository.TicketReplyRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class DataExportCollectorTest {

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var favoriteRepository: FavoriteRepository

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var supportTicketRepository: SupportTicketRepository

    @Mock lateinit var ticketReplyRepository: TicketReplyRepository

    @Mock lateinit var inboxNotificationRepository: InboxNotificationRepository

    @Mock lateinit var notificationPreferenceRepository: NotificationPreferenceRepository

    @Mock lateinit var auditRepository: AuditRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var payoutRepository: PayoutRepository

    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository

    @Mock lateinit var pendingPhoneChangeRepository: com.qleex.auth.sender.PendingPhoneChangeRepository

    @Mock lateinit var pendingEmailChangeRepository: com.qleex.notifications.email.PendingEmailChangeRepository

    private lateinit var collector: DataExportCollector

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @BeforeEach
    fun setUp() {
        collector = DataExportCollector(
            userAuthIdentityRepository,
            bookingRepository,
            reviewRepository,
            favoriteRepository,
            paymentRepository,
            supportTicketRepository,
            ticketReplyRepository,
            inboxNotificationRepository,
            notificationPreferenceRepository,
            // Stage 5 — V71 settings + category opt-outs.
            org.mockito.kotlin.mock(),
            org.mockito.kotlin.mock(),
            auditRepository,
            masterProfileRepository,
            masterServiceRepository,
            masterScheduleRepository,
            masterScheduleExceptionRepository,
            masterPortfolioPhotoRepository,
            payoutRepository,
            refreshTokenRepository,
            pendingPhoneChangeRepository,
            pendingEmailChangeRepository,
        )
    }

    private fun stubCommonRepos() {
        whenever(userAuthIdentityRepository.findAllByUserId(userId)).thenReturn(emptyList())
        // B9 — DataExportCollector uses paged keyset iteration now, not the
        // legacy unbounded `findAllByClientIdOrderByStartsAtDesc`. Test mock
        // updated to match — empty Page<Booking> from any pageable arg.
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(eq(userId), any()))
            .thenReturn(PageImpl(emptyList()))
        whenever(reviewRepository.findAllByClientIdOrderByCreatedAtDesc(userId)).thenReturn(emptyList())
        whenever(favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(userId)).thenReturn(emptyList())
        whenever(supportTicketRepository.findAllByAuthorIdOrderByUpdatedAtDesc(eq(userId), any()))
            .thenReturn(PageImpl(emptyList()))
        whenever(inboxNotificationRepository.findAllByUserIdOrderByCreatedAtDesc(eq(userId), any()))
            .thenReturn(PageImpl(emptyList()))
        whenever(notificationPreferenceRepository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(auditRepository.findByActorIdOrderByCreatedAtDesc(eq(userId), any()))
            .thenReturn(PageImpl(emptyList()))
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        // V69 — pending phone changes (Stage 3). Default to empty so existing
        // tests don't have to know about the new section.
        whenever(pendingPhoneChangeRepository.findAllByUserId(userId)).thenReturn(emptyList())
        // V49 — pending email changes (Stage 3 review C2). Same default.
        whenever(pendingEmailChangeRepository.findAllByUserId(userId)).thenReturn(emptyList())
    }

    @Test
    fun `collect batches ticket replies — single query for all tickets`() {
        val user = testUser(id = userId)
        stubCommonRepos()

        val ticket1 = SupportTicket(author = user, type = TicketType.GENERAL).apply {
            val f = SupportTicket::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        val ticket2 = SupportTicket(author = user, type = TicketType.GENERAL).apply {
            val f = SupportTicket::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }

        whenever(supportTicketRepository.findAllByAuthorIdOrderByUpdatedAtDesc(eq(userId), any()))
            .thenReturn(PageImpl(listOf(ticket1, ticket2)))

        val reply1 = TicketReply(ticket = ticket1, author = user, message = "Reply 1")
        val reply2 = TicketReply(ticket = ticket2, author = user, message = "Reply 2")
        whenever(ticketReplyRepository.findAllByTicketIdInAndIsInternalFalseOrderByCreatedAtAsc(any()))
            .thenReturn(listOf(reply1, reply2))

        val result = collector.collect(user)

        verify(ticketReplyRepository, times(1))
            .findAllByTicketIdInAndIsInternalFalseOrderByCreatedAtAsc(any())
        assertEquals(2, result.tickets.size)
    }

    @Test
    fun `collect batches favorite master names`() {
        val user = testUser(id = userId)
        stubCommonRepos()

        val masterProfile = MasterProfile(user = user, displayName = "Master 1", city = "Москва").apply {
            val f = MasterProfile::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }

        val fav = Favorite(user = user, master = masterProfile)
        whenever(favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(userId)).thenReturn(listOf(fav))
        whenever(masterProfileRepository.findAllById(any<List<UUID>>())).thenReturn(listOf(masterProfile))

        val result = collector.collect(user)

        assertEquals(1, result.favorites.size)
        assertEquals("Master 1", result.favoritesMasterNames[masterProfile.id])
    }

    @Test
    fun `collect caps notifications at page size`() {
        val user = testUser(id = userId)
        stubCommonRepos()

        val notifs = (1..3).map { InboxNotification(user = user, type = NotificationType.BOOKING_CONFIRMED, title = "T", body = "B") }
        whenever(inboxNotificationRepository.findAllByUserIdOrderByCreatedAtDesc(eq(userId), any()))
            .thenReturn(PageImpl(notifs, Pageable.ofSize(10000), 15000))

        val result = collector.collect(user)

        assertEquals(15000, result.notifications.totalElements)
        assertEquals(3, result.notifications.numberOfElements)
    }

    @Test
    fun `collect includes inactive master services`() {
        val user = testUser(id = userId, role = Role.MASTER)
        stubCommonRepos()

        val profile = MasterProfile(user = user, displayName = "M", city = "Москва").apply {
            val f = MasterProfile::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        val activeSvc = MasterService(master = profile, name = "Active", priceKopecks = 100, durationMinutes = 30)
        val inactiveSvc = MasterService(master = profile, name = "Inactive", priceKopecks = 200, durationMinutes = 45).apply { isActive = false }
        whenever(masterServiceRepository.findAllByMasterId(profile.id!!)).thenReturn(listOf(activeSvc, inactiveSvc))
        whenever(masterScheduleRepository.findAllByMasterId(profile.id!!)).thenReturn(emptyList())
        whenever(masterScheduleExceptionRepository.findAllByMasterId(profile.id!!)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)).thenReturn(emptyList())
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(eq(profile.id!!), any()))
            .thenReturn(PageImpl(emptyList()))
        whenever(reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(profile.id!!)).thenReturn(emptyList())
        whenever(payoutRepository.findAllByMasterIdOrderByCreatedAtDesc(profile.id!!)).thenReturn(emptyList())

        val result = collector.collect(user)

        assertEquals(2, result.masterServices!!.size)
        assertTrue(result.masterServices!!.any { !it.isActive })
    }

    @Test
    fun `collect returns empty data for new user`() {
        val user = testUser(id = userId)
        stubCommonRepos()

        val result = collector.collect(user)

        assertTrue(result.clientBookings.isEmpty())
        assertTrue(result.identities.isEmpty())
        assertNull(result.masterProfile)
        // Stage 3 — Section is always present (default empty) so the export
        // shape is stable for clients consuming the JSON schema.
        assertTrue(result.pendingPhoneChanges.isEmpty())
        assertTrue(result.pendingEmailChanges.isEmpty())
    }

    @Test
    fun `collect includes pending phone changes for 152-ФЗ subject access`() {
        val user = testUser(id = userId)
        stubCommonRepos()
        val pending = com.qleex.auth.sender.PendingPhoneChange(
            user = user,
            oldPhone = "+79991234500",
            newPhone = "+79991234567",
            revertTokenHash = "h",
            oldPhoneAlertSentAt = java.time.Instant.parse("2026-05-25T10:00:00Z"),
            revertExpiresAt = java.time.Instant.parse("2026-05-26T10:00:00Z"),
            createdAt = java.time.Instant.parse("2026-05-25T10:00:00Z"),
        )
        whenever(pendingPhoneChangeRepository.findAllByUserId(userId)).thenReturn(listOf(pending))

        val result = collector.collect(user)

        assertEquals(1, result.pendingPhoneChanges.size)
        assertEquals("+79991234500", result.pendingPhoneChanges[0].oldPhone)
        assertEquals("+79991234567", result.pendingPhoneChanges[0].newPhone)
    }

    @Test
    fun `collect includes pending email changes for 152-ФЗ subject access (Stage 3 review C2)`() {
        val user = testUser(id = userId)
        stubCommonRepos()
        val pending = com.qleex.notifications.email.PendingEmailChange(
            user = user,
            oldEmail = "old@example.com",
            newEmail = "new@example.com",
            revertTokenHash = "h",
            oldEmailAlertSentAt = java.time.Instant.parse("2026-05-25T10:00:00Z"),
            revertExpiresAt = java.time.Instant.parse("2026-05-26T10:00:00Z"),
            createdAt = java.time.Instant.parse("2026-05-25T10:00:00Z"),
        )
        whenever(pendingEmailChangeRepository.findAllByUserId(userId)).thenReturn(listOf(pending))

        val result = collector.collect(user)

        assertEquals(1, result.pendingEmailChanges.size)
        assertEquals("old@example.com", result.pendingEmailChanges[0].oldEmail)
        assertEquals("new@example.com", result.pendingEmailChanges[0].newEmail)
    }
}
