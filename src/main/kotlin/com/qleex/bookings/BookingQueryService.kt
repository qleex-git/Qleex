package com.qleex.bookings

import com.qleex.admin.dto.AdminBookingDetailDto
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.BookingReviewDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.PagedResponse
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.contact.PiiMasker
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Read-only application service for booking queries.
 *
 * **Owns**: Actor-scoped booking retrieval, pagination, detail composition.
 * All methods are @Transactional(readOnly = true).
 *
 * **Never**: Mutations, outbox events, audit logging, payment writes.
 *
 * **Returns**: DTOs only -- never JPA entities as public API.
 */
@Service
class BookingQueryService(
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val paymentQueryService: PaymentQueryService,
    private val bookingServiceItemRepository: BookingServiceItemRepository,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val reviewRepository: ReviewRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val clock: Clock,
) {

    companion object {
        // Hard cap for the legacy (no date-range) path. A very busy master could accumulate
        // tens of thousands of bookings; without a bound the query loads the whole history
        // into the JPA session (OOM risk). Callers needing more must use getMyBookingsPaged.
        private const val LEGACY_LIMIT = 500
    }

    @Transactional(readOnly = true)
    fun getMyBookings(
        user: User,
        status: BookingStatus? = null,
        from: Instant? = null,
        to: Instant? = null,
    ): List<BookingDto> {
        val isMaster = user.role == Role.MASTER || user.role == Role.ADMIN
        val master = if (isMaster) masterProfileRepository.findByUserId(user.id!!) else null
        val allBookings = when {
            // Date-range mode (calendar): intersect semantics [from, to)
            from != null && to != null && isMaster -> {
                master ?: return emptyList()
                bookingRepository.findIntersectingRange(master.id!!, from, to, status)
            }
            from != null && to != null -> {
                bookingRepository.findClientIntersectingRange(user.id!!, from, to, status)
            }
            // Legacy mode: cap at LEGACY_LIMIT so a single call cannot OOM the service.
            isMaster -> {
                master ?: return emptyList()
                bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(
                    master.id!!, PageRequest.of(0, LEGACY_LIMIT),
                ).content
            }
            else -> bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(
                user.id!!, PageRequest.of(0, LEGACY_LIMIT),
            ).content
        }
        val bookings = if (from != null || status == null) allBookings else allBookings.filter { it.status == status }
        if (bookings.isEmpty()) return emptyList()

        val bookingIds = bookings.map { it.id!! }
        val reviewedIds = reviewRepository.findBookingIdsWithReview(bookingIds)
        val reviewsByBookingId = if (reviewedIds.isNotEmpty()) {
            reviewRepository.findAllByBookingIdIn(reviewedIds).associateBy { it.booking.id!! }
        } else {
            emptyMap()
        }
        val paymentsByBookingId = paymentQueryService.findDepositsByBookingIds(bookingIds)
        val tipsByBookingId = paymentQueryService.findTipsByBookingIds(bookingIds)
        val tippedIds = tipsByBookingId.filter { it.value.status == PaymentStatus.CAPTURED }.keys
        val clientDtos = if (isMaster && master != null) bookingReadEnrichmentService.batchEnrichClientDtos(bookings, master.id!!) else emptyMap()
        val serviceItemsByBookingId = bookingServiceItemRepository
            .findAllByBookingIdInOrderBySortOrder(bookingIds)
            .groupBy { it.booking.id!! }
        val unreadChatCounts = bookingReadEnrichmentService.getUnreadChatCounts(user.id!!, bookingIds)

        val serviceIds = bookings.map { it.service.id!! }.toSet()
        val serviceIdsWithForm = bookingReadEnrichmentService.findServiceIdsWithActiveForm(serviceIds)
        val bookingIdsWithResponse = bookingReadEnrichmentService.findBookingIdsWithIntakeResponse(bookingIds)
        val ratingStatsByMasterId = bookingReadEnrichmentService.fetchRatingStatsByMasterIds(bookings.map { it.master.id!! })

        return bookings.map { booking ->
            val payment = paymentsByBookingId[booking.id!!]
            val tip = tipsByBookingId[booking.id]
            val items = serviceItemsByBookingId[booking.id!!] ?: emptyList()
            val review = reviewsByBookingId[booking.id]?.let {
                BookingReviewDto(
                    id = it.id!!,
                    rating = it.rating,
                    text = it.text,
                    masterReply = it.masterReply,
                    masterReplyAt = it.masterReplyAt,
                    createdAt = it.createdAt,
                )
            }
            val receipt = bookingReadEnrichmentService.buildReceipt(booking, payment, tip, items)
            bookingReadEnrichmentService.assembleDto(
                booking,
                paymentStatus = payment?.status,
                depositConfirmationUrl = payment?.confirmationUrl,
                hasReview = booking.id in reviewedIds,
                hasTip = booking.id in tippedIds,
                clientDto = clientDtos[booking.client.id!!],
                serviceItems = items,
                unreadChatCount = unreadChatCounts[booking.id!!] ?: 0,
                hasIntakeForm = booking.service.id in serviceIdsWithForm,
                intakeResponseSubmitted = booking.id in bookingIdsWithResponse,
                review = review,
                receipt = receipt,
                ratingStats = ratingStatsByMasterId[booking.master.id!!],
            )
        }
    }

    @Transactional(readOnly = true)
    fun getMyBookingsPaged(user: User, page: Int, size: Int, status: BookingStatus? = null): PagedResponse<BookingDto> {
        val isMaster = user.role == Role.MASTER || user.role == Role.ADMIN
        val master = if (isMaster) masterProfileRepository.findByUserId(user.id!!) else null
        val pageable = PageRequest.of(page, size)
        val bookingsPage = when {
            isMaster -> {
                master ?: return PagedResponse(emptyList(), page, size, 0, 0, false)
                bookingRepository.findAllFiltered(status, null, master.id!!, null, null, pageable)
            }
            else -> bookingRepository.findAllFiltered(status, user.id!!, null, null, null, pageable)
        }
        val bookings = bookingsPage.content
        if (bookings.isEmpty()) return PagedResponse(emptyList(), page, size, bookingsPage.totalElements, bookingsPage.totalPages, bookingsPage.hasNext())

        val bookingIds = bookings.map { it.id!! }
        val reviewedIds = reviewRepository.findBookingIdsWithReview(bookingIds)
        val reviewsByBookingId = if (reviewedIds.isNotEmpty()) {
            reviewRepository.findAllByBookingIdIn(reviewedIds).associateBy { it.booking.id!! }
        } else {
            emptyMap()
        }
        val paymentsByBookingId = paymentQueryService.findDepositsByBookingIds(bookingIds)
        val tipsByBookingId = paymentQueryService.findTipsByBookingIds(bookingIds)
        val tippedIds = tipsByBookingId.filter { it.value.status == PaymentStatus.CAPTURED }.keys
        val clientDtos = if (isMaster && master != null) bookingReadEnrichmentService.batchEnrichClientDtos(bookings, master.id!!) else emptyMap()
        val serviceItemsByBookingId = bookingServiceItemRepository
            .findAllByBookingIdInOrderBySortOrder(bookingIds)
            .groupBy { it.booking.id!! }
        val unreadChatCounts = bookingReadEnrichmentService.getUnreadChatCounts(user.id!!, bookingIds)

        val serviceIds = bookings.map { it.service.id!! }.toSet()
        val serviceIdsWithForm = bookingReadEnrichmentService.findServiceIdsWithActiveForm(serviceIds)
        val bookingIdsWithResponse = bookingReadEnrichmentService.findBookingIdsWithIntakeResponse(bookingIds)
        val ratingStatsByMasterId = bookingReadEnrichmentService.fetchRatingStatsByMasterIds(bookings.map { it.master.id!! })

        val items = bookings.map { booking ->
            val payment = paymentsByBookingId[booking.id!!]
            val tip = tipsByBookingId[booking.id]
            val svcItems = serviceItemsByBookingId[booking.id!!] ?: emptyList()
            val review = reviewsByBookingId[booking.id]?.let {
                BookingReviewDto(
                    id = it.id!!,
                    rating = it.rating,
                    text = it.text,
                    masterReply = it.masterReply,
                    masterReplyAt = it.masterReplyAt,
                    createdAt = it.createdAt,
                )
            }
            val receipt = bookingReadEnrichmentService.buildReceipt(booking, payment, tip, svcItems)
            bookingReadEnrichmentService.assembleDto(
                booking,
                paymentStatus = payment?.status,
                depositConfirmationUrl = payment?.confirmationUrl,
                hasReview = booking.id in reviewedIds,
                hasTip = booking.id in tippedIds,
                clientDto = clientDtos[booking.client.id!!],
                serviceItems = svcItems,
                unreadChatCount = unreadChatCounts[booking.id!!] ?: 0,
                hasIntakeForm = booking.service.id in serviceIdsWithForm,
                intakeResponseSubmitted = booking.id in bookingIdsWithResponse,
                review = review,
                receipt = receipt,
                ratingStats = ratingStatsByMasterId[booking.master.id!!],
            )
        }

        return PagedResponse(
            items = items,
            page = bookingsPage.number,
            size = bookingsPage.size,
            totalElements = bookingsPage.totalElements,
            totalPages = bookingsPage.totalPages,
            hasNext = bookingsPage.hasNext(),
        )
    }

    @Transactional(readOnly = true)
    fun getBooking(user: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        val isClient = booking.client.id == user.id
        val isMaster = booking.master.user.id == user.id
        if (!isClient && !isMaster) throw NotFoundException("Запись не найдена")

        val payment = paymentQueryService.findByBookingId(booking.id!!)
        val tipPayment = paymentQueryService.findTipByBookingId(booking.id!!)
        val reviewEntity = reviewRepository.findByBookingId(booking.id!!)
        val hasReview = reviewEntity != null
        val reviewDto = reviewEntity?.let {
            BookingReviewDto(
                id = it.id!!,
                rating = it.rating,
                text = it.text,
                masterReply = it.masterReply,
                masterReplyAt = it.masterReplyAt,
                createdAt = it.createdAt,
            )
        }
        val hasTip = tipPayment?.let { it.status == PaymentStatus.CAPTURED } ?: false

        val clientDto = if (isMaster) {
            val now = Instant.now(clock)
            val noShowSince = now.minus(BookingService.NO_SHOW_WINDOW_DAYS, ChronoUnit.DAYS)
            val lateCancelSince = now.minus(BookingService.LATE_CANCEL_WINDOW_DAYS, ChronoUnit.DAYS)
            val clientId = booking.client.id!!
            val clientNote = bookingReadEnrichmentService.findClientNote(booking.master.id!!, clientId)
            val crmSlim = bookingReadEnrichmentService.assembleSlim(booking.master.id!!, clientId, booking.client.name, now)
            val identities = userAuthIdentityRepository.findAllByUserId(clientId)
            val phone = identities.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId
            val email = identities.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId
            bookingReadEnrichmentService.assembleClientDto(
                booking.client.name,
                booking.client.avatarUrl,
                bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, booking.master.id!!, BookingStatus.COMPLETED),
                bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW),
                bookingRepository.countNoShowsByClientSince(clientId, noShowSince),
                bookingRepository.countLateCancellationsByClientSince(clientId, lateCancelSince),
                note = clientNote?.note,
                alert = crmSlim.alert,
                tags = crmSlim.tags,
                segment = crmSlim.segment,
                internalRating = crmSlim.internalRating,
                lastVisitNotes = crmSlim.lastVisitNotes,
                maskedPhone = phone?.let { PiiMasker.maskPhone(it) },
                maskedEmail = email?.let { PiiMasker.maskEmail(it) },
            )
        } else {
            null
        }

        val serviceItems = bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(booking.id!!)
        val hasIntakeForm = bookingReadEnrichmentService.hasActiveIntakeForm(booking.service.id!!)
        val intakeResponseSubmitted = bookingReadEnrichmentService.hasIntakeResponse(booking.id!!)
        val receipt = bookingReadEnrichmentService.buildReceipt(booking, payment, tipPayment, serviceItems)

        return bookingReadEnrichmentService.assembleDto(
            booking,
            paymentStatus = payment?.status,
            depositConfirmationUrl = payment?.confirmationUrl,
            hasReview = hasReview,
            hasTip = hasTip,
            clientDto = clientDto,
            serviceItems = serviceItems,
            hasIntakeForm = hasIntakeForm,
            intakeResponseSubmitted = intakeResponseSubmitted,
            review = reviewDto,
            receipt = receipt,
        )
    }

    @Transactional(readOnly = true)
    fun getAdminBookingDetail(bookingId: UUID): AdminBookingDetailDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        val payment = paymentQueryService.findByBookingId(booking.id!!)

        return AdminBookingDetailDto(
            booking = bookingReadEnrichmentService.assembleDto(booking, paymentStatus = payment?.status),
            paymentStatus = payment?.status?.name,
            paymentMode = booking.paymentMode.name,
            promoCode = booking.promoCode?.code,
            discountAmountKopecks = booking.discountAmountKopecks,
            rescheduleCount = booking.rescheduleCount,
            cancelledBy = booking.cancelledBy?.name,
            isLateCancellation = booking.isLateCancellation,
        )
    }
}
