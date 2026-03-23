package com.qleex.users

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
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
import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.payments.entity.Payment
import com.qleex.payments.payout.entity.Payout
import com.qleex.payments.payout.repository.PayoutRepository
import com.qleex.payments.repository.PaymentRepository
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
    val auditEvents: Page<AuditEvent>,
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
    private val auditRepository: AuditRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val payoutRepository: PayoutRepository,
) {

    companion object {
        private const val NOTIFICATIONS_CAP = 10_000
        private const val AUDIT_CAP = 10_000
    }

    @Transactional(readOnly = true)
    fun collect(user: User): RawExportData {
        val userId = user.id!!

        val identities = userAuthIdentityRepository.findAllByUserId(userId)

        // Client bookings + denormalized names
        val clientBookings = bookingRepository.findAllByClientIdOrderByStartsAtDesc(userId)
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
            masterBookings = bookingRepository.findAllByMasterIdOrderByStartsAtDesc(masterId)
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
            auditEvents = auditEvents,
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
}
