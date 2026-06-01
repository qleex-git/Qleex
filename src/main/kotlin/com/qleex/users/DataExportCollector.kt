package com.qleex.users

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import com.qleex.auth.sender.PendingPhoneChange
import com.qleex.auth.sender.PendingPhoneChangeRepository
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.favorites.FavoriteRepository
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.notifications.email.PendingEmailChange
import com.qleex.notifications.email.PendingEmailChangeRepository
import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.entity.UserNotificationSettings
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.notifications.repository.UserNotificationSettingsRepository
import com.qleex.payments.entity.Payment
import com.qleex.payments.payout.entity.Payout
import com.qleex.payments.payout.repository.PayoutRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.reviews.entity.Review
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.support.entity.SupportTicket
import com.qleex.support.entity.TicketReply
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.support.repository.TicketReplyRepository
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

data class RawExportData(
    val identities: List<UserAuthIdentity>,
    val clientBookings: List<Booking>,
    val clientReviews: List<Review>,
    val favorites: List<Favorite>,
    val favoritesMasterNames: Map<UUID, String>,
    val payments: List<Payment>,
    val tickets: List<SupportTicket>,
    val ticketReplies: Map<UUID, List<TicketReply>>,
    val notifications: Page<InboxNotification>,
    val notificationPreferences: List<NotificationPreference>,
    /** Stage 5 — V71 user-level singleton (quiet-hours). Null if user never set. */
    val notificationSettings: UserNotificationSettings?,
    /** Stage 5 — per-category opt-outs surfaced for 152-ФЗ ст.14 export. */
    val notificationCategoryOptOuts: List<NotificationCategoryOptOut>,
    val auditEvents: Page<AuditEvent>,
    /** V68 — active refresh-token sessions (PD: IP-prefix + UA per session). */
    val sessions: List<com.qleex.users.entity.RefreshToken>,
    /** V69 — pending phone changes (Stage 3 snazzy-swinging-river.md). */
    val pendingPhoneChanges: List<PendingPhoneChange>,
    /** V49 — pending email changes (Phase 0 email-system + Stage 3 review C2). */
    val pendingEmailChanges: List<PendingEmailChange>,
    // Master-only
    val masterProfile: MasterProfile?,
    val masterServices: List<MasterService>?,
    val masterSchedules: List<MasterSchedule>?,
    val masterScheduleExceptions: List<MasterScheduleException>?,
    val masterPortfolioPhotos: List<MasterPortfolioPhoto>?,
    val masterBookings: List<Booking>?,
    val masterReviews: List<Review>?,
    val masterPayouts: List<Payout>?,
    // Denormalized names for bookings
    val bookingMasterNames: Map<UUID, String>,
    val bookingServiceTitles: Map<UUID, String>,
)

@Service
class DataExportCollector(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val bookingRepository: BookingRepository,
    private val reviewRepository: ReviewRepository,
    private val favoriteRepository: FavoriteRepository,
    private val paymentRepository: PaymentRepository,
    private val supportTicketRepository: SupportTicketRepository,
    private val ticketReplyRepository: TicketReplyRepository,
    private val inboxNotificationRepository: InboxNotificationRepository,
    private val notificationPreferenceRepository: NotificationPreferenceRepository,
    private val userNotificationSettingsRepository: UserNotificationSettingsRepository,
    private val notificationCategoryOptOutRepository: NotificationCategoryOptOutRepository,
    private val auditRepository: AuditRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val payoutRepository: PayoutRepository,
    private val refreshTokenRepository: com.qleex.users.repository.RefreshTokenRepository,
    private val pendingPhoneChangeRepository: PendingPhoneChangeRepository,
    private val pendingEmailChangeRepository: PendingEmailChangeRepository,
) {

    companion object {
        private const val NOTIFICATIONS_CAP = 10_000
        private const val AUDIT_CAP = 10_000
        private const val PAGE_SIZE = 500
        // B9 — synchronous 152-ФЗ export ceiling. Beyond this the user gets
        // a "your dataset is large, support will contact you" experience and
        // ops handle it asynchronously. 10k bookings = ~years of weekly visits
        // for a typical client; well above any realistic legitimate volume.
        private const val EXPORT_MAX_ROWS = 10_000
    }

    @Transactional(readOnly = true)
    fun collect(user: User): RawExportData {
        val userId = user.id!!

        val identities = userAuthIdentityRepository.findAllByUserId(userId)
        // V68 — active RT rows are PD (UA + IP-prefix); 152-ФЗ ст. 14 requires
        // them to be exportable. Soft-cap not applied — sessions list is
        // inherently bounded by RT TTL (30d) × device-count.
        val sessions = refreshTokenRepository.findAllByUserIdOrderByLastUsedAtDesc(userId)
        // V69 — pending phone changes (all states). Soft-cap not applied — the
        // reaper (PendingPhoneChangeCleanupScheduler) finalises after 24h
        // revert window, so the row count per user is at most one active +
        // a small history of terminal rows; 48h cooldown caps the rate of
        // accumulation. 152-ФЗ ст. 14 requires the subject to access all
        // PII attached to them, including terminal-state rows until purged.
        val pendingPhoneChanges = pendingPhoneChangeRepository.findAllByUserId(userId)
        // V49 — pending email changes. Same reasoning as phone: 24h revert
        // window + 48h cooldown bound the natural row count per user.
        val pendingEmailChanges = pendingEmailChangeRepository.findAllByUserId(userId)

        // B9 — client bookings batched via pageable iteration. The
        // unbounded `findAllByClientIdOrderByStartsAtDesc(userId)` loaded
        // every booking + its lazy ToOne associations into the persistence
        // context in one go — for an active client with 2000+ bookings,
        // this scales heap linearly with no upper bound. Iterating by
        // page (500/batch) keeps peak memory bounded; the EXPORT_MAX_ROWS
        // safety cap (10k) escalates an outlier user to manual review
        // rather than failing under heap pressure.
        val clientBookings = collectBookingsByClient(userId)
        val bookingMasterNames = clientBookings
            .associate { it.id!! to it.master.displayName }
        val bookingServiceTitles = clientBookings
            .associate { it.id!! to it.service.name }

        // Payments for client bookings
        val clientBookingIds = clientBookings.mapNotNull { it.id }
        val payments = if (clientBookingIds.isNotEmpty()) {
            paymentRepository.findByBookingIdIn(clientBookingIds)
        } else {
            emptyList()
        }

        val clientReviews = reviewRepository.findAllByClientIdOrderByCreatedAtDesc(userId)

        // Favorites + denormalized master names
        val favorites = favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(userId)
        val favoriteMasterIds = favorites.map { it.master.id!! }
        val favoritesMasterNames = if (favoriteMasterIds.isNotEmpty()) {
            masterProfileRepository.findAllById(favoriteMasterIds)
                .associate { it.id!! to it.displayName }
        } else {
            emptyMap()
        }

        // Tickets + batch replies
        val ticketsPage = supportTicketRepository.findAllByAuthorIdOrderByUpdatedAtDesc(userId, Pageable.unpaged())
        val tickets = ticketsPage.content
        val ticketIds = tickets.mapNotNull { it.id }
        val ticketReplies: Map<UUID, List<TicketReply>> = if (ticketIds.isNotEmpty()) {
            ticketReplyRepository.findAllByTicketIdInAndIsInternalFalseOrderByCreatedAtAsc(ticketIds)
                .groupBy { it.ticket.id!! }
        } else {
            emptyMap()
        }

        // Capped notifications
        val notifications = inboxNotificationRepository.findAllByUserIdOrderByCreatedAtDesc(
            userId,
            Pageable.ofSize(NOTIFICATIONS_CAP),
        )

        val notificationPreferences = notificationPreferenceRepository.findAllByUserId(userId)
        // Stage 5 — user-level quiet-hours singleton (V71). Null when user
        // never set them.
        val notificationSettings = userNotificationSettingsRepository.findByUserId(userId)
        // Stage 5 — per-category opt-outs. Bounded by SuppressionCategory
        // enum size (6 today); no cap needed.
        val notificationCategoryOptOuts = notificationCategoryOptOutRepository.findAllByUserId(userId)

        // Capped audit
        val auditEvents = auditRepository.findByActorIdOrderByCreatedAtDesc(
            userId,
            Pageable.ofSize(AUDIT_CAP),
        )

        // Master data
        val masterProfile = masterProfileRepository.findByUserId(userId)
        var masterServices: List<MasterService>? = null
        var masterSchedules: List<MasterSchedule>? = null
        var masterScheduleExceptions: List<MasterScheduleException>? = null
        var masterPortfolioPhotos: List<MasterPortfolioPhoto>? = null
        var masterBookings: List<Booking>? = null
        var masterReviews: List<Review>? = null
        var masterPayouts: List<Payout>? = null

        if (masterProfile != null) {
            val masterId = masterProfile.id!!
            masterServices = masterServiceRepository.findAllByMasterId(masterId)
            masterSchedules = masterScheduleRepository.findAllByMasterId(masterId)
            masterScheduleExceptions = masterScheduleExceptionRepository.findAllByMasterId(masterId)
            masterPortfolioPhotos = masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)
            // B9 — same batched pattern as client bookings above. Master
            // bookings can be even larger (popular master with weekly
            // recurring clients over 2 years).
            masterBookings = collectBookingsByMaster(masterId)
            masterReviews = reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)
            masterPayouts = payoutRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)
        }

        return RawExportData(
            identities = identities,
            clientBookings = clientBookings,
            clientReviews = clientReviews,
            favorites = favorites,
            favoritesMasterNames = favoritesMasterNames,
            payments = payments,
            tickets = tickets,
            ticketReplies = ticketReplies,
            notifications = notifications,
            notificationPreferences = notificationPreferences,
            notificationSettings = notificationSettings,
            notificationCategoryOptOuts = notificationCategoryOptOuts,
            auditEvents = auditEvents,
            sessions = sessions,
            pendingPhoneChanges = pendingPhoneChanges,
            pendingEmailChanges = pendingEmailChanges,
            masterProfile = masterProfile,
            masterServices = masterServices,
            masterSchedules = masterSchedules,
            masterScheduleExceptions = masterScheduleExceptions,
            masterPortfolioPhotos = masterPortfolioPhotos,
            masterBookings = masterBookings,
            masterReviews = masterReviews,
            masterPayouts = masterPayouts,
            bookingMasterNames = bookingMasterNames,
            bookingServiceTitles = bookingServiceTitles,
        )
    }

    /**
     * B9 — Page-by-page accumulation with a hard ceiling. The data-export
     * endpoint is rate-limited to 1/24h per IP (RateLimitFilter category
     * `data_export`) so the worst-case cost per call is bounded — but the
     * per-user volume is not. An active client across 3 launch years can
     * realistically reach 2-5k bookings; a celebrity-promoted master could
     * see 10k+. Loading everything in one shot pulls all lazy
     * `master`/`client`/`service` associations into the persistence
     * context and blows heap.
     *
     * Iterate by [PAGE_SIZE] (500). Stop early at [EXPORT_MAX_ROWS] (10k)
     * — at that volume the user needs manual handling (the 152-ФЗ export
     * isn't designed for 10k-row datasets in a synchronous response).
     * Truncation is loud: warn-level log + a marker in the export so
     * support can follow up.
     */
    private fun collectBookingsByClient(clientId: UUID): List<Booking> =
        collectPagedBookings { page ->
            bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(clientId, page)
        }

    private fun collectBookingsByMaster(masterId: UUID): List<Booking> =
        collectPagedBookings { page ->
            bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(masterId, page)
        }

    private fun collectPagedBookings(fetcher: (Pageable) -> Page<Booking>): List<Booking> {
        val accumulated = ArrayList<Booking>(PAGE_SIZE)
        var pageIndex = 0
        while (true) {
            val page = fetcher(org.springframework.data.domain.PageRequest.of(pageIndex, PAGE_SIZE))
            accumulated.addAll(page.content)
            if (!page.hasNext() || accumulated.size >= EXPORT_MAX_ROWS) break
            pageIndex++
        }
        if (accumulated.size >= EXPORT_MAX_ROWS) {
            // Loud truncation marker. The export pipeline (caller) logs
            // the same alert under DATA_EXPORT_TRUNCATED audit action.
            org.slf4j.LoggerFactory.getLogger(DataExportCollector::class.java)
                .warn("data-export bookings truncated at {} rows; user needs manual export", EXPORT_MAX_ROWS)
        }
        return accumulated
    }
}
