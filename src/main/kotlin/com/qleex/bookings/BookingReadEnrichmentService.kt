package com.qleex.bookings

import com.qleex.bookings.dto.BookingClientDto
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.BookingReceiptDto
import com.qleex.bookings.dto.BookingReviewDto
import com.qleex.bookings.dto.BookingServiceItemDto
import com.qleex.bookings.dto.CancellationInfoDto
import com.qleex.bookings.dto.ReceiptLineDto
import com.qleex.bookings.dto.RescheduleInfoDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.RescheduleBlockedReason
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.ClientCountProjection
import com.qleex.chat.BookingChatPolicy
import com.qleex.chat.ChatService
import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.clientnotes.ClientNoteRepository
import com.qleex.clientnotes.ClientTagAssignmentRepository
import com.qleex.intake.repository.IntakeFormRepository
import com.qleex.intake.repository.IntakeResponseRepository
import com.qleex.masters.MasterBadgeService
import com.qleex.notifications.contact.PiiMasker
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.dto.BookingPromoDto
import com.qleex.reviews.ReviewPolicy
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

@Component
class BookingReadEnrichmentService(
    private val reviewRepository: ReviewRepository,
    private val clientNoteRepository: ClientNoteRepository,
    private val clientTagAssignmentRepository: ClientTagAssignmentRepository,
    private val clientCrmAssembler: ClientCrmAssembler,
    private val chatService: ChatService,
    private val chatPolicy: BookingChatPolicy,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val intakeFormRepository: IntakeFormRepository,
    private val intakeResponseRepository: IntakeResponseRepository,
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
) {
    private val cancelDateFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm")

    data class MasterRatingStats(val avgRating: Double?, val reviewCount: Long)

    fun assembleDto(
        booking: Booking,
        paymentStatus: PaymentStatus? = null,
        depositConfirmationUrl: String? = null,
        hasReview: Boolean = false,
        hasTip: Boolean = false,
        clientDto: BookingClientDto? = null,
        autopayCompleted: Boolean = false,
        requiresReconfirmation: Boolean = false,
        reconfirmationIntentId: UUID? = null,
        serviceItems: List<BookingServiceItem> = emptyList(),
        unreadChatCount: Int = 0,
        hasIntakeForm: Boolean = false,
        intakeResponseSubmitted: Boolean = false,
        review: BookingReviewDto? = null,
        receipt: BookingReceiptDto? = null,
        // Pre-fetched rating stats for batch paths — if null we fall back to per-master
        // queries (kept for single-booking callers). Batch callers avoid N+1 by passing
        // pre-computed values via ReviewRepository.averageRatingsByMasterIdIn / countsByMasterIdIn.
        ratingStats: MasterRatingStats? = null,
    ): BookingDto {
        val now = Instant.now(clock)
        val cancelDeadline = booking.startsAt.minus(booking.master.cancellationWindowHours.toLong(), ChronoUnit.HOURS)
        val isActive = booking.status in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)
        val canCancelFree = isActive && now.isBefore(cancelDeadline)
        val isCompleted = booking.status == BookingStatus.COMPLETED
        val isFinal = booking.status in listOf(BookingStatus.COMPLETED, BookingStatus.CANCELLED)

        val cancelMessage = when {
            !isActive -> ""
            canCancelFree -> "Бесплатная отмена до ${formatCancelDeadline(cancelDeadline, booking.master.timezone)}"
            else -> "Поздняя отмена: депозит удерживается"
        }

        // B-BE-H2: read from denormalized cache on the master entity (always
        // loaded with the booking) — eliminates the prior 2 extra queries per
        // single-booking enrichment. `ratingStats` is still honored as an
        // override for legacy callers and tests, but the fallback is now the
        // entity field, not a fresh DB query.
        val avgRating = ratingStats?.avgRating ?: booking.master.avgRating?.toDouble()
        val reviewCount = ratingStats?.reviewCount ?: booking.master.reviewCount.toLong()
        val badges = MasterBadgeService.buildBadges(avgRating, reviewCount)

        val minRescheduleAt = now.plus(booking.master.minAdvanceMinutes.toLong(), ChronoUnit.MINUTES)
        val rescheduleBlockedReason = when {
            !isActive -> RescheduleBlockedReason.BOOKING_NOT_ACTIVE
            !now.isBefore(booking.startsAt) -> RescheduleBlockedReason.PAST_START_TIME
            booking.startsAt.isBefore(minRescheduleAt) -> RescheduleBlockedReason.TOO_SOON
            booking.rescheduleCount >= BookingService.MAX_RESCHEDULES -> RescheduleBlockedReason.MAX_RESCHEDULES
            !booking.master.isActive -> RescheduleBlockedReason.MASTER_INACTIVE
            !booking.service.isActive -> RescheduleBlockedReason.SERVICE_INACTIVE
            else -> null
        }
        val canReschedule = rescheduleBlockedReason == null
        val rescheduleBlockedMessage = when (rescheduleBlockedReason) {
            RescheduleBlockedReason.BOOKING_NOT_ACTIVE -> null
            RescheduleBlockedReason.PAST_START_TIME -> null
            RescheduleBlockedReason.TOO_SOON -> "Перенос недоступен менее чем за ${booking.master.minAdvanceMinutes} минут до записи"
            RescheduleBlockedReason.MAX_RESCHEDULES -> "Достигнут лимит переносов"
            RescheduleBlockedReason.MASTER_INACTIVE -> "Мастер временно не принимает записи"
            RescheduleBlockedReason.SERVICE_INACTIVE -> "Услуга больше недоступна"
            null -> null
        }
        val rescheduleInfo = RescheduleInfoDto(
            canRescheduleFree = canReschedule && canCancelFree,
            freeUntil = if (canReschedule) cancelDeadline else null,
            message = when {
                !canReschedule -> ""
                canCancelFree -> "Бесплатный перенос до ${formatCancelDeadline(cancelDeadline, booking.master.timezone)}"
                else -> "Поздний перенос: депозит за текущую запись не возвращается"
            },
            reasonBlocked = rescheduleBlockedReason,
            reasonBlockedMessage = rescheduleBlockedMessage,
            rescheduleCount = booking.rescheduleCount,
            maxReschedules = BookingService.MAX_RESCHEDULES,
            remainingReschedules = (BookingService.MAX_RESCHEDULES - booking.rescheduleCount).coerceAtLeast(0),
        )

        val servicesDto = if (serviceItems.isNotEmpty()) {
            serviceItems.map {
                BookingServiceItemDto(
                    serviceId = it.service?.id,
                    title = it.serviceName,
                    durationMinutes = it.durationMinutes,
                    price = (it.priceKopecks / 100).toInt(),
                    variantId = it.variantId,
                    variantName = it.variantName,
                )
            }
        } else {
            listOf(
                BookingServiceItemDto(
                    serviceId = booking.service.id!!,
                    title = booking.service.name,
                    durationMinutes = booking.service.durationMinutes,
                    price = (booking.service.priceKopecks / 100).toInt(),
                )
            )
        }

        val promoDto = if (booking.promoCode != null && booking.discountAmountKopecks > 0) {
            BookingPromoDto(
                code = booking.promoCode!!.code,
                discountRubles = (booking.discountAmountKopecks / 100).toInt(),
                promoCodeId = booking.promoCode!!.id!!,
            )
        } else {
            null
        }

        return BookingDto.from(
            b = booking,
            paymentStatus = paymentStatus,
            depositConfirmationUrl = depositConfirmationUrl,
            hasReview = hasReview,
            canReview = ReviewPolicy.canCreate(booking, hasReview, now),
            reviewWindowEndsAt = ReviewPolicy.reviewDeadline(booking),
            canCancel = isActive && now.isBefore(booking.startsAt),
            canBookAgain = isFinal && booking.master.isActive && booking.service.isActive,
            cancellation = CancellationInfoDto(
                canCancelFree = canCancelFree,
                freeUntil = if (isActive) cancelDeadline else null,
                message = cancelMessage,
            ),
            badges = badges,
            hasTip = hasTip,
            now = now,
            canReschedule = canReschedule,
            reschedule = rescheduleInfo,
            promo = promoDto,
            masterNote = if (clientDto != null) booking.masterNote else null,
            services = servicesDto,
            client = clientDto,
            recurringBookingId = booking.recurringBooking?.id,
            autopayCompleted = autopayCompleted,
            requiresReconfirmation = requiresReconfirmation,
            reconfirmationIntentId = reconfirmationIntentId,
            unreadChatCount = unreadChatCount,
            chatAvailable = chatPolicy.isChatAvailable(booking, now),
            chatWritable = chatPolicy.canWrite(booking.client, booking, now) || chatPolicy.canWrite(booking.master.user, booking, now),
            chatWritableUntil = chatPolicy.chatWritableUntil(booking),
            clientRequest = booking.clientRequest,
            bookingNumber = BookingNumberFormatter.format(booking.bookingNumber),
            hasIntakeForm = hasIntakeForm,
            intakeResponseSubmitted = intakeResponseSubmitted,
            review = review,
            receipt = receipt,
            salonMasterId = booking.salonMaster?.id,
            salonMasterName = booking.salonMaster?.displayName,
        )
    }

    private fun formatCancelDeadline(deadline: Instant, timezone: String): String {
        val zone = try { ZoneId.of(timezone) } catch (_: Exception) { ZoneOffset.UTC }
        return cancelDateFormatter.withZone(zone).format(deadline)
    }

    private fun toCountMap(rows: List<ClientCountProjection>): Map<UUID, Long> =
        rows.associate { it.getClientId() to it.getCount() }

    private fun computeRiskLevel(hasNoShowFlag: Boolean, hasLateCancelFlag: Boolean): String = when {
        hasNoShowFlag && hasLateCancelFlag -> "HIGH"
        hasNoShowFlag || hasLateCancelFlag -> "MEDIUM"
        else -> "NONE"
    }

    fun assembleClientDto(
        clientName: String?,
        clientAvatarUrl: String? = null,
        completedWithMaster: Long,
        noShowsAllTime: Long,
        recentNoShows: Long,
        lateCancellations: Long,
        note: String? = null,
        alert: String? = null,
        tags: List<com.qleex.clientnotes.dto.TagDto> = emptyList(),
        segment: com.qleex.clientnotes.enums.ClientSegment? = null,
        internalRating: Int? = null,
        lastVisitNotes: String? = null,
        maskedPhone: String? = null,
        maskedEmail: String? = null,
    ): BookingClientDto {
        val hasNoShowFlag = recentNoShows >= BookingService.NO_SHOW_FLAG_THRESHOLD
        val hasLateCancelFlag = lateCancellations >= BookingService.LATE_CANCEL_FLAG_THRESHOLD
        val riskLevel = computeRiskLevel(hasNoShowFlag, hasLateCancelFlag)

        val signals = buildList {
            if (!hasNoShowFlag && !hasLateCancelFlag) {
                if (completedWithMaster >= BookingService.TRUSTED_REGULAR_THRESHOLD) add("trusted_regular")
                else if (completedWithMaster >= BookingService.RETURNING_CLIENT_THRESHOLD) add("returning_client")
            }
            if (hasNoShowFlag) add("frequent_no_show")
            if (hasLateCancelFlag) add("frequent_late_cancel")
        }

        val actionHint = when (riskLevel) {
            "HIGH", "MEDIUM" -> "Рекомендуем предоплату"
            else -> null
        }

        return BookingClientDto(
            name = clientName,
            avatarUrl = clientAvatarUrl,
            completedBookings = completedWithMaster.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            noShowCount = noShowsAllTime.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            recentNoShowCount = recentNoShows.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            lateCancellationCount = lateCancellations.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            riskLevel = riskLevel,
            signals = signals,
            actionHint = actionHint,
            note = note,
            alert = alert,
            tags = tags,
            segment = segment,
            internalRating = internalRating,
            lastVisitNotes = lastVisitNotes,
            maskedPhone = maskedPhone,
            maskedEmail = maskedEmail,
        )
    }

    fun buildReceipt(
        booking: Booking,
        deposit: Payment?,
        tip: Payment?,
        serviceItems: List<BookingServiceItem>,
    ): BookingReceiptDto? {
        if (deposit == null) return null
        val isPaid = deposit.status in listOf(PaymentStatus.CAPTURED, PaymentStatus.AUTHORIZED)
        if (!isPaid) return null

        val lines = mutableListOf<ReceiptLineDto>()

        // Service lines
        if (serviceItems.isNotEmpty()) {
            serviceItems.forEach {
                lines += ReceiptLineDto(label = it.serviceName, amount = (it.priceKopecks / 100).toInt(), type = "SERVICE")
            }
        } else {
            lines += ReceiptLineDto(
                label = booking.service.name,
                amount = (booking.service.priceKopecks / 100).toInt(),
                type = "SERVICE",
            )
        }

        // Discount
        if (booking.discountAmountKopecks > 0) {
            lines += ReceiptLineDto(
                label = "Скидка" + (booking.promoCode?.let { " (${it.code})" } ?: ""),
                amount = -(booking.discountAmountKopecks / 100).toInt(),
                type = "DISCOUNT",
            )
        }

        // Tip
        if (tip != null && tip.status == PaymentStatus.CAPTURED) {
            lines += ReceiptLineDto(
                label = "Чаевые",
                amount = ((tip.capturedAmountKopecks ?: tip.amountKopecks) / 100).toInt(),
                type = "TIP",
            )
        }

        val depositAmount = ((deposit.capturedAmountKopecks ?: deposit.amountKopecks) / 100).toInt()
        val tipAmount = if (tip?.status == PaymentStatus.CAPTURED) ((tip.capturedAmountKopecks ?: tip.amountKopecks) / 100).toInt() else 0

        val card = deposit.savedPaymentMethod
        return BookingReceiptDto(
            lines = lines,
            total = depositAmount + tipAmount,
            cardType = card?.cardType,
            cardLast4 = card?.cardLast4,
            paidAt = deposit.capturedAt ?: deposit.createdAt,
        )
    }

    // --- Thin delegation helpers used by BookingQueryService ---

    /**
     * Batch-fetch master rating stats (avg + count) in two queries total, irrespective of
     * booking count or distinct-master count. Callers of [assembleDto] pass the per-master
     * lookup to avoid the per-booking N+1 that hurts scheduler batches the most.
     */
    fun fetchRatingStatsByMasterIds(masterIds: Collection<UUID>): Map<UUID, MasterRatingStats> {
        if (masterIds.isEmpty()) return emptyMap()
        val unique = masterIds.toSet()
        val avgs = reviewRepository.averageRatingsByMasterIdIn(unique).associate { it.getMasterId() to it.getAvgRating() }
        val counts = reviewRepository.countsByMasterIdIn(unique).associate { it.getMasterId() to it.getCount() }
        return unique.associateWith { MasterRatingStats(avgs[it], counts[it] ?: 0L) }
    }

    fun getUnreadChatCounts(userId: UUID, bookingIds: List<UUID>): Map<UUID, Int> =
        chatService.getUnreadCountForBookings(userId, bookingIds)

    fun findServiceIdsWithActiveForm(serviceIds: Set<UUID>): Set<UUID> =
        if (serviceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(serviceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }

    fun findBookingIdsWithIntakeResponse(bookingIds: List<UUID>): Set<UUID> =
        if (bookingIds.isNotEmpty()) {
            intakeResponseRepository.findBookingIdsWithResponse(bookingIds)
        } else {
            emptySet()
        }

    fun findClientNote(masterId: UUID, clientId: UUID) =
        clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)

    fun assembleSlim(masterId: UUID, clientId: UUID, clientName: String?, now: Instant) =
        clientCrmAssembler.assembleSlim(masterId, clientId, clientName, now)

    fun hasActiveIntakeForm(serviceId: UUID): Boolean =
        intakeFormRepository.findByServiceIdAndIsActiveTrue(serviceId) != null

    fun hasIntakeResponse(bookingId: UUID): Boolean =
        intakeResponseRepository.existsByBookingId(bookingId)

    fun batchEnrichClientDtos(bookings: List<Booking>, masterId: UUID): Map<UUID, BookingClientDto> {
        val clientIds = bookings.map { it.client.id!! }.distinct()
        if (clientIds.isEmpty()) return emptyMap()

        val now = Instant.now(clock)
        val noShowSince = now.minus(BookingService.NO_SHOW_WINDOW_DAYS, ChronoUnit.DAYS)
        val lateCancelSince = now.minus(BookingService.LATE_CANCEL_WINDOW_DAYS, ChronoUnit.DAYS)

        val noShowAllTimeMap = toCountMap(bookingRepository.countNoShowsByClientIds(clientIds))
        val recentNoShowMap = toCountMap(bookingRepository.countRecentNoShowsByClientIds(clientIds, noShowSince))
        val lateCancelMap = toCountMap(bookingRepository.countLateCancellationsByClientIdsSince(clientIds, lateCancelSince))
        val completedMap = toCountMap(bookingRepository.countCompletedByClientIdsAndMaster(clientIds, masterId))
        val clientNameMap = bookings.associate { it.client.id!! to it.client.name }
        val clientAvatarMap = bookings.associate { it.client.id!! to it.client.avatarUrl }

        // Batch-load CRM data
        val noteMap = clientNoteRepository.findAllByMasterIdAndClientIdIn(masterId, clientIds)
            .associateBy { it.client.id!! }
        val tagAssignments = clientTagAssignmentRepository.findAllByMasterIdAndClientIdIn(masterId, clientIds)
            .groupBy { it.client.id!! }
        val lastNotes = bookingRepository.findLastMasterNoteByClientIdsAndMaster(clientIds, masterId)
            .associateBy { it.getClientId() }

        // Compute segments batch
        val visitDates = bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(clientIds, masterId)
            .groupBy { it.getClientId() }

        // Batch-load auth identities for masked contact
        val identitiesByUser = userAuthIdentityRepository.findAllByUserIdIn(clientIds)
            .groupBy { it.user.id!! }

        return clientIds.associateWith { cid ->
            val clientNote = noteMap[cid]
            val clientTags = tagAssignments[cid]?.map {
                com.qleex.clientnotes.dto.TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color)
            } ?: emptyList()

            val completed = completedMap[cid] ?: 0L
            val dates = visitDates[cid]?.map { it.getStartsAt() }?.sorted() ?: emptyList()
            val lastVisitAt = dates.lastOrNull()
            val totalVisits = completed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val segment = clientCrmAssembler.computeSegment(totalVisits, lastVisitAt, now)

            val ids = identitiesByUser[cid] ?: emptyList()
            val phone = ids.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId
            val email = ids.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId

            assembleClientDto(
                clientNameMap[cid],
                clientAvatarMap[cid],
                completed,
                noShowAllTimeMap[cid] ?: 0L,
                recentNoShowMap[cid] ?: 0L,
                lateCancelMap[cid] ?: 0L,
                note = clientNote?.note,
                alert = clientNote?.alert,
                tags = clientTags,
                segment = segment,
                internalRating = clientNote?.internalRating?.toInt(),
                lastVisitNotes = lastNotes[cid]?.getMasterNote(),
                maskedPhone = phone?.let { PiiMasker.maskPhone(it) },
                maskedEmail = email?.let { PiiMasker.maskEmail(it) },
            )
        }
    }
}
