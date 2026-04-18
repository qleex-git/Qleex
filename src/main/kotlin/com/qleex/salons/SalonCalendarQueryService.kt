package com.qleex.salons

import com.qleex.bookings.BookingReadEnrichmentService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.BookingReviewDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.salons.dto.SalonCalendarColumnDto
import com.qleex.salons.dto.SalonCalendarDto
import com.qleex.salons.dto.SalonMasterScheduleDto
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SalonCalendarQueryService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val scheduleRepository: SalonMasterScheduleRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val bookingServiceItemRepository: BookingServiceItemRepository,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val paymentQueryService: PaymentQueryService,
    private val reviewRepository: ReviewRepository,
) {
    companion object {
        private const val MAX_RANGE_DAYS = 90L
        private const val UNASSIGNED_LABEL = "Не назначен"
    }

    @Transactional(readOnly = true)
    fun getSalonCalendar(
        user: User,
        from: Instant,
        to: Instant,
        status: BookingStatus? = null,
    ): SalonCalendarDto {
        validateRange(from, to)

        val masterProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")

        // Load active salon masters with schedules
        val salonMasters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
        val schedulesByMaster = salonMasters.associate { sm ->
            sm.id!! to scheduleRepository.findAllBySalonMasterId(sm.id!!).map { SalonMasterScheduleDto.from(it) }
        }

        // Load all bookings for the owner's master profile in range (with salonMaster eagerly fetched)
        val allBookings = bookingRepository.findSalonIntersectingRange(masterProfile.id!!, from, to, status)

        // Batch enrich bookings (reuses BookingQueryService pattern)
        val enrichedBookings = batchEnrich(allBookings, masterProfile.id!!, user.id!!)

        // Group by salonMaster id (null = unassigned)
        val bookingsByMaster = enrichedBookings.groupBy { it.salonMasterId }

        // Build columns: unassigned first (if non-empty), then salon masters by sortOrder
        val columns = mutableListOf<SalonCalendarColumnDto>()

        val unassignedBookings = bookingsByMaster[null] ?: emptyList()
        if (unassignedBookings.isNotEmpty()) {
            columns += SalonCalendarColumnDto(
                salonMasterId = null,
                displayName = UNASSIGNED_LABEL,
                avatarUrl = null,
                isUnassigned = true,
                schedule = emptyList(),
                bookingCount = unassignedBookings.size,
                bookings = unassignedBookings,
            )
        }

        // All active masters — always returned (even with 0 bookings)
        for (sm in salonMasters) {
            val masterBookings = bookingsByMaster[sm.id] ?: emptyList()
            columns += SalonCalendarColumnDto(
                salonMasterId = sm.id,
                displayName = sm.displayName,
                avatarUrl = sm.avatarUrl,
                isUnassigned = false,
                schedule = schedulesByMaster[sm.id] ?: emptyList(),
                bookingCount = masterBookings.size,
                bookings = masterBookings,
            )
        }

        return SalonCalendarDto(
            columns = columns,
            totalBookings = enrichedBookings.size,
            unassignedCount = unassignedBookings.size,
        )
    }

    private fun batchEnrich(
        bookings: List<Booking>,
        masterId: UUID,
        userId: UUID,
    ): List<BookingDto> {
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
        val clientDtos = bookingReadEnrichmentService.batchEnrichClientDtos(bookings, masterId)
        val serviceItemsByBookingId = bookingServiceItemRepository
            .findAllByBookingIdInOrderBySortOrder(bookingIds)
            .groupBy { it.booking.id!! }
        val unreadChatCounts = bookingReadEnrichmentService.getUnreadChatCounts(userId, bookingIds)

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

    private fun validateRange(from: Instant, to: Instant) {
        if (!from.isBefore(to)) {
            throw BusinessRuleException("Параметр from должен быть раньше to")
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw BusinessRuleException("Максимальный диапазон — $MAX_RANGE_DAYS дней")
        }
    }
}
