package com.qleex.bookings

import com.qleex.admin.dto.AdminBookingActionResult
import com.qleex.admin.dto.AdminBookingDetailDto
import com.qleex.audit.AuditService
import com.qleex.bookings.dto.BookingClientDto
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.BookingServiceItemDto
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CancellationInfoDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.dto.RescheduleInfoDto
import com.qleex.bookings.dto.ReschedulePaymentAction
import com.qleex.bookings.dto.RescheduleResultDto
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.enums.RescheduleBlockedReason
import com.qleex.bookings.intent.BookingIntentService
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.bookings.repository.ClientCountProjection
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.common.response.ErrorCode
import com.qleex.common.response.PagedResponse
import com.qleex.giftcards.entity.GiftCardUsage
import com.qleex.masters.MasterBadgeService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.ClosedReason
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.resolveDayAvailability
import com.qleex.notifications.contact.PiiMasker
import com.qleex.payments.DepositOptions
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentService
import com.qleex.payments.TipOptions
import com.qleex.payments.dto.CreateTipDto
import com.qleex.payments.dto.TipResultDto
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.PromoCodeService
import com.qleex.promo.dto.BookingPromoDto
import com.qleex.reviews.ReviewPolicy
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.subscriptions.SubscriptionService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.waitlist.WaitlistService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class BookingService(
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val outboxService: OutboxService,
    private val paymentService: PaymentService,
    private val subscriptionService: SubscriptionService,
    private val promoCodeService: PromoCodeService,
    private val reviewRepository: ReviewRepository,
    private val auditService: AuditService,
    private val recurringBookingService: RecurringBookingService,
    private val serviceBundleResolver: ServiceBundleResolver,
    private val bookingServiceItemRepository: BookingServiceItemRepository,
    private val clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository,
    private val clientTagAssignmentRepository: com.qleex.clientnotes.ClientTagAssignmentRepository,
    private val clientCrmAssembler: com.qleex.clientnotes.ClientCrmAssembler,
    private val chatService: com.qleex.chat.ChatService,
    private val chatPolicy: com.qleex.chat.BookingChatPolicy,
    private val waitlistService: WaitlistService,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val bookingFundingResolver: BookingFundingResolver,
    private val bookingFundingReversalService: BookingFundingReversalService,
    private val giftCardService: com.qleex.giftcards.GiftCardService,
    private val giftCardUsageRepository: com.qleex.giftcards.repository.GiftCardUsageRepository,
    private val packageService: com.qleex.packages.PackageService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val timeBlockRepository: com.qleex.masters.repository.MasterTimeBlockRepository,
    private val slotEngine: SlotEngine,
    private val intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository,
    private val intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository,
    private val bookingIntentService: BookingIntentService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val cancelDateFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm")

    companion object {
        const val MIN_LEAD_TIME_MINUTES = 30L
        const val MAX_LATE_CANCELLATIONS = 3
        const val LATE_CANCELLATION_WINDOW_DAYS = 7L
        const val MAX_NO_SHOWS = 3
        const val NO_SHOW_BLOCK_WINDOW_DAYS = 30L
        const val TIP_MIN_RUBLES = 50
        const val TIP_MAX_RUBLES = 10_000
        const val TIP_WINDOW_DAYS = 30L
        const val NO_SHOW_FLAG_THRESHOLD = 2
        const val LATE_CANCEL_FLAG_THRESHOLD = 3
        const val LATE_CANCEL_WINDOW_DAYS = 90L
        const val NO_SHOW_WINDOW_DAYS = 365L
        const val RETURNING_CLIENT_THRESHOLD = 1
        const val TRUSTED_REGULAR_THRESHOLD = 3
        const val MAX_RESCHEDULES = 2
    }

    private fun shouldAutoConfirm(service: MasterService, masterId: UUID): Boolean =
        service.autoConfirm || subscriptionService.isPremiumMaster(masterId)

    private fun validateBookingLeadTime(startsAt: Instant, master: MasterProfile) {
        val now = Instant.now(clock)
        val minAt = now.plus(master.minAdvanceMinutes.toLong(), ChronoUnit.MINUTES)
        if (startsAt.isBefore(minAt))
            throw BusinessRuleException("Запись доступна не менее чем за ${master.minAdvanceMinutes} мин")
        val maxAt = now.plus(master.maxAdvanceDays.toLong(), ChronoUnit.DAYS)
        if (startsAt.isAfter(maxAt))
            throw BusinessRuleException("Запись доступна не более чем за ${master.maxAdvanceDays} дн. вперёд")
    }

    @Transactional
    fun createBooking(client: User, dto: CreateBookingDto): BookingDto {
        val since = Instant.now(clock).minus(LATE_CANCELLATION_WINDOW_DAYS, ChronoUnit.DAYS)
        val count = bookingRepository.countLateCancellationsByClientSince(client.id!!, since)
        if (count >= MAX_LATE_CANCELLATIONS) {
            throw BusinessRuleException("Booking temporarily unavailable due to frequent late cancellations")
        }

        val noShowSince = Instant.now(clock).minus(NO_SHOW_BLOCK_WINDOW_DAYS, ChronoUnit.DAYS)
        val noShowCount = bookingRepository.countNoShowsByClientSince(client.id, noShowSince)
        if (noShowCount >= MAX_NO_SHOWS) {
            throw BusinessRuleException("Booking temporarily unavailable due to frequent no-shows")
        }

        val master = masterProfileRepository.findById(dto.masterId)
            .orElseThrow { NotFoundException("Master not found") }
        if (!master.isActive) throw BusinessRuleException("Master is not active")
        if (master.user.status != com.qleex.users.enums.UserStatus.ACTIVE) {
            throw BusinessRuleException("Мастер недоступен для записи")
        }

        validateBookingLeadTime(dto.startsAt, master)

        // Multi-service: resolve bundle (validates all services)
        if (dto.recurring != null && !dto.additionalServiceIds.isNullOrEmpty()) {
            throw BusinessRuleException("Multi-service bookings are not supported for recurring series")
        }
        val bundle = serviceBundleResolver.resolve(
            dto.serviceId, dto.additionalServiceIds, master.id!!,
            variantId = dto.variantId, additionalVariantIds = dto.additionalVariantIds,
        )
        val service = bundle.services.first() // primary — for Booking.service FK

        val endsAt = dto.startsAt.plusSeconds(bundle.totalDurationSeconds)

        validateWithinSchedule(master, dto.startsAt, endsAt)
        checkNoOverlap(master, dto.startsAt, endsAt)

        val autoConfirm = shouldAutoConfirm(service, master.id!!)

        // Resolve payment mode
        val paymentMode = dto.paymentMode ?: PaymentMode.DEPOSIT_PLUS_CASH
        if (paymentMode == PaymentMode.FULL_CARD && !paymentFlowProperties.fullCardEnabled) {
            throw BusinessRuleException("Full card payment is not yet available")
        }

        // Validate promo + FULL_CARD requirement
        if (dto.promoCode != null && paymentMode != PaymentMode.FULL_CARD) {
            throw BusinessRuleException("Промокод доступен только при полной оплате картой")
        }

        // Package + promo/gift card mutual exclusion
        if (dto.clientPackageId != null && dto.promoCode != null) {
            throw BusinessRuleException("Пакет нельзя комбинировать с промокодом")
        }
        if (dto.clientPackageId != null && dto.giftCardCode != null) {
            throw BusinessRuleException("Пакет нельзя комбинировать с сертификатом")
        }

        // Recurring + promo guard
        if (dto.recurring != null && dto.promoCode != null) {
            throw BusinessRuleException("Promo codes not supported for recurring bookings")
        }

        val primaryResolved = bundle.resolvedItems.first()
        val booking = try {
            bookingRepository.saveAndFlush(
                Booking(
                    client = client,
                    master = master,
                    service = service,
                    startsAt = dto.startsAt,
                    endsAt = endsAt,
                    status = if (autoConfirm) BookingStatus.CONFIRMED else BookingStatus.PENDING,
                    paymentMode = paymentMode,
                    servicePriceSnapshotKopecks = bundle.totalPriceKopecks,
                    depositPercentSnapshot = paymentFlowProperties.depositPercent,
                    clientRequest = TextNormalizer.normalizeOrNull(dto.clientRequest, 500),
                    bookingNumber = bookingRepository.nextBookingNumber(),
                    variant = primaryResolved.variant,
                    variantNameSnapshot = primaryResolved.variant?.name,
                )
            )
        } catch (ex: DataIntegrityViolationException) {
            if (BookingConstraintHelper.isOverlapViolation(ex))
                throw BusinessRuleException("Это время уже занято. Попробуйте другой слот")
            throw ex
        }

        // Create service line items through aggregate (cascade will persist)
        bundle.resolvedItems.forEachIndexed { index, resolved ->
            booking.serviceItems.add(
                BookingServiceItem(
                    booking = booking, service = resolved.service,
                    serviceName = resolved.service.name,
                    priceKopecks = resolved.effectivePriceKopecks,
                    durationMinutes = resolved.effectiveDurationMinutes,
                    sortOrder = index,
                    variantId = resolved.variant?.id,
                    variantName = resolved.variant?.name,
                )
            )
        }
        bookingRepository.save(booking)

        // Apply promo code after booking is persisted (needs id for usage row)
        if (dto.promoCode != null) {
            val promoResult = promoCodeService.applyToBooking(
                client.id, dto.promoCode, booking, bundle.totalPriceKopecks,
            )
            booking.promoCode = promoResult.promoCode
            booking.discountAmountKopecks = promoResult.discountKopecks
            bookingRepository.save(booking)
        }

        // Resolve funding source (gift card, package, or standard payment)
        val effectivePrice = booking.servicePriceSnapshotKopecks - booking.discountAmountKopecks
        val funding = bookingFundingResolver.resolve(
            effectivePriceKopecks = effectivePrice,
            giftCardCode = dto.giftCardCode,
            clientPackageId = dto.clientPackageId,
            user = client,
            masterId = master.id!!,
            serviceId = service.id!!,
            hasPromo = dto.promoCode != null,
        )

        val depositResult = when (funding) {
            is BookingFunding.StandardPayment -> {
                val depositOptions = DepositOptions(
                    savedPaymentMethodId = dto.savedPaymentMethodId,
                    savePaymentMethod = dto.savePaymentMethod == true,
                    deviceId = dto.deviceId,
                    userId = client.id,
                )
                paymentService.initiateDeposit(booking, depositOptions)
            }
            is BookingFunding.GiftCardOnly -> {
                giftCardService.reserveBalance(funding.giftCard.id!!, funding.amountKopecks, master.id!!)
                giftCardUsageRepository.save(
                    GiftCardUsage(giftCard = funding.giftCard, booking = booking, amountKopecks = funding.amountKopecks),
                )
                booking.giftCard = funding.giftCard
                booking.giftCardAmountKopecks = funding.amountKopecks
                bookingRepository.save(booking)
                InitiateDepositResult(UUID.randomUUID(), null)
            }
            is BookingFunding.GiftCardPlusCard -> {
                giftCardService.reserveBalance(funding.giftCard.id!!, funding.giftCardAmountKopecks, master.id!!)
                giftCardUsageRepository.save(
                    GiftCardUsage(giftCard = funding.giftCard, booking = booking, amountKopecks = funding.giftCardAmountKopecks),
                )
                booking.giftCard = funding.giftCard
                booking.giftCardAmountKopecks = funding.giftCardAmountKopecks
                bookingRepository.save(booking)
                val depositOptions = DepositOptions(
                    savedPaymentMethodId = dto.savedPaymentMethodId,
                    savePaymentMethod = dto.savePaymentMethod == true,
                    deviceId = dto.deviceId,
                    userId = client.id,
                )
                paymentService.initiateDeposit(booking, depositOptions)
            }
            is BookingFunding.PackageSession -> {
                packageService.consumeSession(funding.clientPackage.id!!, master.id!!, service.id!!)
                booking.clientPackage = funding.clientPackage
                bookingRepository.save(booking)
                InitiateDepositResult(UUID.randomUUID(), null)
            }
        }

        // Create recurring series if requested
        if (dto.recurring != null) {
            val series = recurringBookingService.createSeries(client, master, service, dto.startsAt, dto.recurring)
            booking.recurringBooking = series
            bookingRepository.save(booking)
        }

        outboxService.publish(DomainEvent.BookingCreated(booking.id!!, booking.toNotificationData()))
        meterRegistry.counter("bookings.created").increment()

        // Auto-convert matching booking intent
        runCatching {
            bookingIntentService.convertFromBooking(client.id!!, master.id!!, service.id!!, dto.startsAt, booking.id!!)
        }

        val bookingDate = dto.startsAt.atZone(resolveZone(master.timezone)).toLocalDate()
        waitlistService.markBookedIfMatching(client.id!!, master.id!!, service.id!!, bookingDate, booking.id!!)

        return buildDto(
            booking,
            depositConfirmationUrl = depositResult.confirmationUrl,
            autopayCompleted = depositResult.autopayCompleted,
            requiresReconfirmation = depositResult.requiresReconfirmation,
            reconfirmationIntentId = depositResult.reconfirmationIntentId,
        )
    }

    @Transactional
    fun confirmBooking(masterUser: User, bookingId: UUID): BookingDto {
        val booking = getBookingOwnedByMaster(masterUser, bookingId)
        if (booking.status != BookingStatus.PENDING) {
            throw BusinessRuleException("Only PENDING bookings can be confirmed")
        }
        booking.status = BookingStatus.CONFIRMED
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        // Update running average response time (only manual confirmations)
        val responseMinutes = Duration.between(booking.createdAt, Instant.now(clock)).toMinutes().toDouble()
        val master = booking.master
        val newCount = master.confirmCount + 1
        master.avgResponseMinutes = ((master.avgResponseMinutes ?: 0.0) * master.confirmCount + responseMinutes) / newCount
        master.confirmCount = newCount

        outboxService.publish(DomainEvent.BookingConfirmed(booking.id!!, booking.toNotificationData()))

        return buildDto(booking)
    }

    @Transactional
    fun cancelBooking(requestingUser: User, bookingId: UUID, dto: CancelBookingDto): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }

        val cancelledBy = when {
            booking.client.id == requestingUser.id -> CancelledBy.CLIENT
            booking.master.user.id == requestingUser.id -> CancelledBy.MASTER
            else -> throw AccessDeniedException("Not authorized to cancel this booking")
        }

        if (booking.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)) {
            throw BusinessRuleException("Cannot cancel a booking with status ${booking.status}")
        }

        booking.status = BookingStatus.CANCELLED
        booking.cancelledBy = cancelledBy
        booking.cancelReason = dto.reason

        val isLate = cancelledBy == CancelledBy.CLIENT &&
            Duration.between(Instant.now(clock), booking.startsAt).toHours() < booking.master.cancellationWindowHours
        booking.isLateCancellation = isLate

        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        val paymentAction = paymentService.resolvePaymentAction(booking, cancelledBy, isLate)
        paymentService.executePaymentAction(booking.id!!, paymentAction)

        // Gift card reversal (always restore on any cancellation)
        if (booking.giftCard != null && booking.giftCardAmountKopecks > 0) {
            giftCardService.restoreBalance(booking.giftCard!!.id!!, booking.giftCardAmountKopecks)
        }

        // Package session reversal (always restore on any cancellation)
        if (booking.clientPackage != null) {
            packageService.restoreSession(booking.clientPackage!!.id!!)
        }

        // Promo usage lifecycle: return on full refund, consume on penalty
        if (booking.promoCode != null) {
            when (paymentAction) {
                is PaymentAction.VoidAuth, is PaymentAction.RefundFull, PaymentAction.NoAction ->
                    promoCodeService.returnOnCancel(booking.id!!, paymentAction::class.simpleName)
                is PaymentAction.CaptureDeposit, is PaymentAction.RefundPartial, is PaymentAction.CaptureFull ->
                    promoCodeService.markConsumed(booking.id!!)
            }
        }

        outboxService.publish(DomainEvent.BookingCancelled(booking.id!!, booking.toNotificationData()))
        meterRegistry.counter("bookings.cancelled").increment()

        return buildDto(booking)
    }

    @Transactional
    fun completeBooking(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")

        if (booking.status == BookingStatus.COMPLETED) return buildDto(booking) // idempotent
        if (booking.status !in listOf(BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED)) {
            throw BusinessRuleException("Only CONFIRMED or CLIENT_ARRIVED bookings can be completed")
        }
        booking.status = BookingStatus.COMPLETED
        booking.completedAt = Instant.now(clock)
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        if (booking.promoCode != null) {
            promoCodeService.markConsumed(booking.id!!)
        }

        outboxService.publish(DomainEvent.BookingCompleted(booking.id!!, booking.toNotificationData()))

        return buildDto(booking)
    }

    @Transactional
    fun markNoShow(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")

        if (booking.status == BookingStatus.NO_SHOW) return buildDto(booking) // idempotent
        if (booking.status != BookingStatus.CONFIRMED) {
            throw BusinessRuleException("Only CONFIRMED bookings can be marked as no-show")
        }
        booking.status = BookingStatus.NO_SHOW
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        val paymentAction = paymentService.resolveNoShowAction(booking)
        paymentService.executePaymentAction(booking.id!!, paymentAction)

        if (booking.promoCode != null) {
            promoCodeService.markConsumed(booking.id!!)
        }

        outboxService.publish(DomainEvent.BookingNoShow(booking.id!!, booking.toNotificationData()))

        return buildDto(booking)
    }

    @Transactional
    fun markClientArrived(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")

        // Idempotent
        if (booking.status == BookingStatus.CLIENT_ARRIVED) return buildDto(booking)
        if (booking.status != BookingStatus.CONFIRMED) {
            throw BusinessRuleException("Only CONFIRMED bookings can be marked as arrived")
        }

        // Time validation: no earlier than 60 min before startsAt
        val earliestArrival = booking.startsAt.minus(60, ChronoUnit.MINUTES)
        if (Instant.now(clock).isBefore(earliestArrival)) {
            throw BusinessRuleException("Нельзя отметить приход раньше чем за 60 минут до записи")
        }

        booking.status = BookingStatus.CLIENT_ARRIVED
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        // Trigger capture for TWO_STAGE
        val action = paymentService.resolveArrivalAction(booking)
        paymentService.executePaymentAction(booking.id!!, action)

        outboxService.publish(DomainEvent.BookingClientArrived(booking.id!!, booking.toNotificationData()))
        meterRegistry.counter("bookings.client_arrived").increment()
        auditService.log("CLIENT_ARRIVED", masterUser.id, "BOOKING", bookingId.toString())

        return buildDto(booking)
    }

    fun getMyBookings(user: User): List<BookingDto> {
        val isMaster = user.role == Role.MASTER || user.role == Role.ADMIN
        val master = if (isMaster) masterProfileRepository.findByUserId(user.id!!) else null
        val bookings = when {
            isMaster -> {
                master ?: return emptyList()
                bookingRepository.findAllByMasterIdOrderByStartsAtDesc(master.id!!)
            }
            else -> bookingRepository.findAllByClientIdOrderByStartsAtDesc(user.id!!)
        }
        if (bookings.isEmpty()) return emptyList()

        val bookingIds = bookings.map { it.id!! }
        val reviewedIds = reviewRepository.findBookingIdsWithReview(bookingIds)
        val paymentsByBookingId = paymentService.findDepositsByBookingIds(bookingIds)
        val tippedIds = paymentService.findBookingIdsWithCapturedTip(bookingIds)
        val clientDtos = if (isMaster && master != null) batchClientDtos(bookings, master.id!!) else emptyMap()
        val serviceItemsByBookingId = bookingServiceItemRepository
            .findAllByBookingIdInOrderBySortOrder(bookingIds)
            .groupBy { it.booking.id!! }
        val unreadChatCounts = chatService.getUnreadCountForBookings(user.id!!, bookingIds)

        val serviceIds = bookings.map { it.service.id!! }.toSet()
        val serviceIdsWithForm = if (serviceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(serviceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }
        val bookingIdsWithResponse = if (bookingIds.isNotEmpty()) {
            intakeResponseRepository.findBookingIdsWithResponse(bookingIds)
        } else {
            emptySet()
        }

        return bookings.map { booking ->
            val payment = paymentsByBookingId[booking.id!!]
            buildDto(
                booking,
                paymentStatus = payment?.status,
                depositConfirmationUrl = payment?.confirmationUrl,
                hasReview = booking.id in reviewedIds,
                hasTip = booking.id in tippedIds,
                clientDto = clientDtos[booking.client.id!!],
                serviceItems = serviceItemsByBookingId[booking.id!!] ?: emptyList(),
                unreadChatCount = unreadChatCounts[booking.id!!] ?: 0,
                hasIntakeForm = booking.service.id in serviceIdsWithForm,
                intakeResponseSubmitted = booking.id in bookingIdsWithResponse,
            )
        }
    }

    fun getMyBookingsPaged(user: User, page: Int, size: Int): PagedResponse<BookingDto> {
        val isMaster = user.role == Role.MASTER || user.role == Role.ADMIN
        val master = if (isMaster) masterProfileRepository.findByUserId(user.id!!) else null
        val pageable = PageRequest.of(page, size)
        val bookingsPage: Page<Booking> = when {
            isMaster -> {
                master ?: return PagedResponse(emptyList(), page, size, 0, 0, false)
                bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(master.id!!, pageable)
            }
            else -> bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(user.id!!, pageable)
        }
        val bookings = bookingsPage.content
        if (bookings.isEmpty()) return PagedResponse(emptyList(), page, size, bookingsPage.totalElements, bookingsPage.totalPages, bookingsPage.hasNext())

        val bookingIds = bookings.map { it.id!! }
        val reviewedIds = reviewRepository.findBookingIdsWithReview(bookingIds)
        val paymentsByBookingId = paymentService.findDepositsByBookingIds(bookingIds)
        val tippedIds = paymentService.findBookingIdsWithCapturedTip(bookingIds)
        val clientDtos = if (isMaster && master != null) batchClientDtos(bookings, master.id!!) else emptyMap()
        val serviceItemsByBookingId = bookingServiceItemRepository
            .findAllByBookingIdInOrderBySortOrder(bookingIds)
            .groupBy { it.booking.id!! }
        val unreadChatCounts = chatService.getUnreadCountForBookings(user.id!!, bookingIds)

        val serviceIds = bookings.map { it.service.id!! }.toSet()
        val serviceIdsWithForm = if (serviceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(serviceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }
        val bookingIdsWithResponse = if (bookingIds.isNotEmpty()) {
            intakeResponseRepository.findBookingIdsWithResponse(bookingIds)
        } else {
            emptySet()
        }

        val items = bookings.map { booking ->
            val payment = paymentsByBookingId[booking.id!!]
            buildDto(
                booking,
                paymentStatus = payment?.status,
                depositConfirmationUrl = payment?.confirmationUrl,
                hasReview = booking.id in reviewedIds,
                hasTip = booking.id in tippedIds,
                clientDto = clientDtos[booking.client.id!!],
                serviceItems = serviceItemsByBookingId[booking.id!!] ?: emptyList(),
                unreadChatCount = unreadChatCounts[booking.id!!] ?: 0,
                hasIntakeForm = booking.service.id in serviceIdsWithForm,
                intakeResponseSubmitted = booking.id in bookingIdsWithResponse,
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

    fun getBooking(user: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        val isClient = booking.client.id == user.id
        val isMaster = booking.master.user.id == user.id
        if (!isClient && !isMaster) throw NotFoundException("Booking not found")

        val payment = paymentService.findByBookingId(booking.id!!)
        val hasReview = reviewRepository.existsByBookingId(booking.id!!)
        val hasTip = paymentService.findTipByBookingId(booking.id!!)
            ?.let { it.status == PaymentStatus.CAPTURED } ?: false

        val clientDto = if (isMaster) {
            val now = Instant.now(clock)
            val noShowSince = now.minus(NO_SHOW_WINDOW_DAYS, ChronoUnit.DAYS)
            val lateCancelSince = now.minus(LATE_CANCEL_WINDOW_DAYS, ChronoUnit.DAYS)
            val clientId = booking.client.id!!
            val clientNote = clientNoteRepository.findByMasterIdAndClientId(booking.master.id!!, clientId)
            val crmSlim = clientCrmAssembler.assembleSlim(booking.master.id!!, clientId, booking.client.name, now)
            val identities = userAuthIdentityRepository.findAllByUserId(clientId)
            val phone = identities.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId
            val email = identities.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId
            buildClientDto(
                booking.client.name,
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
        val hasIntakeForm = intakeFormRepository.findByServiceIdAndIsActiveTrue(booking.service.id!!) != null
        val intakeResponseSubmitted = intakeResponseRepository.existsByBookingId(booking.id!!)

        return buildDto(
            booking,
            paymentStatus = payment?.status,
            depositConfirmationUrl = payment?.confirmationUrl,
            hasReview = hasReview,
            hasTip = hasTip,
            clientDto = clientDto,
            serviceItems = serviceItems,
            hasIntakeForm = hasIntakeForm,
            intakeResponseSubmitted = intakeResponseSubmitted,
        )
    }

    fun getBookingEntity(user: User, bookingId: UUID): Booking {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.client.id != user.id && booking.master.user.id != user.id)
            throw NotFoundException("Booking not found")
        if (booking.status == BookingStatus.CANCELLED)
            throw BusinessRuleException("Calendar export unavailable for cancelled bookings")
        return booking
    }

    @Transactional
    fun updateBookingNote(user: User, bookingId: UUID, dto: com.qleex.clientnotes.dto.UpdateBookingNoteDto): BookingDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != user.id) throw NotFoundException("Booking not found")

        booking.masterNote = dto.note?.ifEmpty { null }
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        return buildDto(booking)
    }

    @Transactional
    fun tipBooking(user: User, bookingId: UUID, dto: CreateTipDto): TipResultDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.client.id != user.id) throw NotFoundException("Booking not found")
        if (booking.status != BookingStatus.COMPLETED)
            throw BusinessRuleException("Tips allowed only for completed bookings")

        val tipDeadline = booking.endsAt.plus(TIP_WINDOW_DAYS, ChronoUnit.DAYS)
        if (Instant.now(clock).isAfter(tipDeadline))
            throw BusinessRuleException("Tip window expired")

        val amount = dto.amountRubles ?: throw BusinessRuleException("Tip amount is required")
        val bookingPriceRubles = booking.servicePriceSnapshotKopecks / 100
        val maxTip = minOf(TIP_MAX_RUBLES, bookingPriceRubles)
        if (amount < TIP_MIN_RUBLES)
            throw BusinessRuleException("Minimum tip is $TIP_MIN_RUBLES₽")
        if (amount > maxTip)
            throw BusinessRuleException("Maximum tip is $maxTip₽")

        val amountKopecks = amount * 100
        val tipOptions = TipOptions(
            savedPaymentMethodId = dto.savedPaymentMethodId,
            deviceId = dto.deviceId,
            userId = user.id,
        )
        val result = paymentService.initiateTip(booking, amountKopecks, tipOptions)

        auditService.log(
            "TIP_CREATED", user.id, "BOOKING", bookingId.toString(),
            """{"amountKopecks":$amountKopecks,"bookingPriceKopecks":${booking.servicePriceSnapshotKopecks}}""",
        )

        return TipResultDto(
            paymentId = result.paymentId,
            confirmationUrl = result.confirmationUrl,
            status = PaymentStatus.PENDING,
            amountRubles = amount,
        )
    }

    @Transactional
    fun rescheduleBooking(user: User, bookingId: UUID, dto: RescheduleBookingDto): RescheduleResultDto {
        val now = Instant.now(clock)
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }

        if (booking.client.id != user.id) throw NotFoundException("Booking not found")

        if (booking.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)) {
            throw BusinessRuleException("Cannot reschedule a booking with status ${booking.status}")
        }

        if (booking.rescheduleCount >= MAX_RESCHEDULES) {
            throw BusinessRuleException(
                "Достигнут лимит переносов ($MAX_RESCHEDULES)",
                com.qleex.common.response.ErrorCode.MAX_RESCHEDULES_REACHED,
            )
        }

        if (dto.startsAt == booking.startsAt) {
            throw BusinessRuleException("Выберите другое время для переноса")
        }

        val master = booking.master
        validateBookingLeadTime(dto.startsAt, master)
        if (!master.isActive) throw BusinessRuleException("Master is not active")
        if (master.user.status != com.qleex.users.enums.UserStatus.ACTIVE) {
            throw BusinessRuleException("Мастер недоступен для записи")
        }

        val service = booking.service
        if (!service.isActive) throw BusinessRuleException("Service is not active")

        // Load line-item snapshots for duration/price calculation
        val oldServiceItems = bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(booking.id!!)
        val totalDurationSeconds = if (oldServiceItems.isNotEmpty()) {
            oldServiceItems.sumOf { it.durationMinutes } * 60L
        } else {
            service.durationMinutes * 60L
        }
        val totalPriceKopecks = if (oldServiceItems.isNotEmpty()) {
            oldServiceItems.sumOf { it.priceKopecks }
        } else {
            service.priceKopecks
        }

        // Cancel old booking
        val isLate = Duration.between(now, booking.startsAt).toHours() < master.cancellationWindowHours
        booking.status = BookingStatus.CANCELLED
        booking.cancelledBy = CancelledBy.CLIENT
        booking.cancelReason = "Перенос записи"
        booking.isLateCancellation = isLate
        booking.updatedAt = now
        bookingRepository.save(booking)

        if (!isLate) {
            // Resolve the correct payment action (void for AUTHORIZED, refund for CAPTURED)
            val cancelAction = paymentService.resolvePaymentAction(booking, CancelledBy.CLIENT, false)
            paymentService.executePaymentAction(booking.id!!, cancelAction)
        }

        // Validate new slot (old booking is now CANCELLED — won't conflict)
        val endsAt = dto.startsAt.plusSeconds(totalDurationSeconds)
        validateWithinSchedule(master, dto.startsAt, endsAt)
        checkNoOverlap(master, dto.startsAt, endsAt)

        // Create new booking
        val autoConfirm = shouldAutoConfirm(service, master.id!!)
        val newBooking = try {
            bookingRepository.saveAndFlush(
                Booking(
                    client = user,
                    master = master,
                    service = service,
                    startsAt = dto.startsAt,
                    endsAt = endsAt,
                    status = if (autoConfirm) BookingStatus.CONFIRMED else BookingStatus.PENDING,
                    paymentMode = booking.paymentMode,
                    servicePriceSnapshotKopecks = totalPriceKopecks,
                    depositPercentSnapshot = paymentFlowProperties.depositPercent,
                    rescheduleCount = booking.rescheduleCount + 1,
                    bookingNumber = bookingRepository.nextBookingNumber(),
                )
            )
        } catch (ex: DataIntegrityViolationException) {
            if (BookingConstraintHelper.isOverlapViolation(ex))
                throw BusinessRuleException("Это время уже занято. Попробуйте другой слот")
            throw ex
        }

        // Copy line-item snapshots to new booking (snapshot-preserving!)
        oldServiceItems.forEach { item ->
            newBooking.serviceItems.add(
                BookingServiceItem(
                    booking = newBooking, service = item.service,
                    serviceName = item.serviceName,
                    priceKopecks = item.priceKopecks,
                    durationMinutes = item.durationMinutes,
                    sortOrder = item.sortOrder,
                )
            )
        }
        if (newBooking.serviceItems.isNotEmpty()) {
            bookingRepository.save(newBooking) // cascade persists items
        }

        val depositResult = paymentService.initiateDeposit(newBooking)

        // Publish event — serviceName from snapshots
        val serviceName = if (oldServiceItems.size > 1) {
            oldServiceItems.joinToString(", ") { it.serviceName }
        } else {
            service.name
        }
        val rescheduleData = RescheduleEventData(
            oldBookingId = booking.id!!,
            newBookingId = newBooking.id!!,
            oldStartsAt = booking.startsAt,
            newStartsAt = newBooking.startsAt,
            oldEndsAt = booking.endsAt,
            newEndsAt = newBooking.endsAt,
            serviceId = service.id!!,
            masterChatId = master.user.telegramMasterChatId,
            clientChatId = user.telegramClientChatId,
            masterId = master.user.id!!,
            clientId = user.id!!,
            masterDisplayName = master.displayName,
            serviceName = serviceName,
            masterTimezone = master.timezone,
            wasRefunded = !isLate,
            rescheduleCount = newBooking.rescheduleCount,
            priceKopecks = newBooking.servicePriceSnapshotKopecks,
            paymentMode = newBooking.paymentMode,
            depositPercent = newBooking.depositPercentSnapshot,
            bookingNumber = BookingNumberFormatter.format(newBooking.bookingNumber),
        )
        outboxService.publish(DomainEvent.BookingRescheduled(newBooking.id!!, rescheduleData))
        meterRegistry.counter("bookings.rescheduled").increment()

        auditService.log(
            "BOOKING_RESCHEDULED", user.id, "BOOKING", newBooking.id.toString(),
            """{"oldBookingId":"${booking.id}","oldStartsAt":"${booking.startsAt}","newStartsAt":"${newBooking.startsAt}","refunded":${!isLate},"rescheduleCount":${newBooking.rescheduleCount}}""",
        )

        // Compute payment outcome
        val hasDeposit = depositResult.confirmationUrl != null
        val paymentAction = when {
            !hasDeposit && !isLate -> ReschedulePaymentAction.NONE
            !isLate -> ReschedulePaymentAction.REFUNDED_AND_RECHARGED
            else -> ReschedulePaymentAction.RETAINED_AND_RECHARGED
        }
        val depositMessage = when (paymentAction) {
            ReschedulePaymentAction.NONE -> "Депозит не требуется"
            ReschedulePaymentAction.REFUNDED_AND_RECHARGED -> "Депозит за прежнюю запись будет возвращён. Возврат обычно занимает 1–3 рабочих дня."
            ReschedulePaymentAction.RETAINED_AND_RECHARGED -> "Депозит за прежнюю запись не возвращается (поздний перенос). Потребуется новый депозит."
        }

        return RescheduleResultDto(
            newBooking = buildDto(newBooking, depositConfirmationUrl = depositResult.confirmationUrl),
            paymentAction = paymentAction,
            depositMessage = depositMessage,
            refundExpected = paymentAction == ReschedulePaymentAction.REFUNDED_AND_RECHARGED,
            requiresNewDeposit = paymentAction != ReschedulePaymentAction.NONE,
        )
    }

    // --- Admin booking management ---

    @Transactional
    fun adminCancelBooking(bookingId: UUID, reason: String, actor: User): AdminBookingActionResult {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        val oldStatus = booking.status

        val allowedFrom = setOf(BookingStatus.PENDING, BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED)
        if (oldStatus !in allowedFrom) {
            throw BusinessRuleException(
                "Cannot cancel a booking with status $oldStatus",
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_CANCEL",
                    "allowedFrom" to allowedFrom.joinToString(",") { it.name }),
            )
        }

        val trimmedReason = reason.trim()
        booking.status = BookingStatus.CANCELLED
        booking.cancelledBy = CancelledBy.SYSTEM
        booking.cancelReason = trimmedReason
        booking.isLateCancellation = false
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        val paymentAction = paymentService.resolvePaymentAction(booking, CancelledBy.SYSTEM, false)
        paymentService.executePaymentAction(booking.id!!, paymentAction)
        val paymentOutcome = paymentAction::class.simpleName

        var promoOutcome: String? = null
        if (booking.promoCode != null) {
            when (paymentAction) {
                is PaymentAction.VoidAuth, is PaymentAction.RefundFull, PaymentAction.NoAction -> {
                    promoCodeService.returnOnCancel(booking.id!!, paymentOutcome)
                    promoOutcome = "RETURNED"
                }
                is PaymentAction.CaptureDeposit, is PaymentAction.RefundPartial, is PaymentAction.CaptureFull -> {
                    promoCodeService.markConsumed(booking.id!!)
                    promoOutcome = "CONSUMED"
                }
            }
        }

        val notificationData = booking.toNotificationData().copy(
            initiatedBy = "ADMIN",
            initiatedByUserId = actor.id,
        )
        outboxService.publish(DomainEvent.BookingCancelled(booking.id!!, notificationData))

        auditService.log(
            "ADMIN_CANCEL_BOOKING", actor.id, "BOOKING", bookingId.toString(),
            """{"oldStatus":"${oldStatus.name}","newStatus":"CANCELLED","reason":"$trimmedReason","paymentOutcome":"$paymentOutcome","promoOutcome":"$promoOutcome"}""",
        )
        meterRegistry.counter("admin.booking.cancel", "oldStatus", oldStatus.name).increment()

        return AdminBookingActionResult(
            booking = buildDto(booking),
            oldStatus = oldStatus.name,
            newStatus = BookingStatus.CANCELLED.name,
            action = "ADMIN_CANCEL",
            changed = true,
            paymentOutcome = paymentOutcome,
            promoOutcome = promoOutcome,
        )
    }

    @Transactional
    fun adminConfirmBooking(bookingId: UUID, reason: String, actor: User): AdminBookingActionResult {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        val oldStatus = booking.status

        if (oldStatus != BookingStatus.PENDING) {
            throw BusinessRuleException(
                "Cannot confirm a booking with status $oldStatus",
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_CONFIRM", "allowedFrom" to "PENDING"),
            )
        }

        val trimmedReason = reason.trim()
        booking.status = BookingStatus.CONFIRMED
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        val notificationData = booking.toNotificationData().copy(
            initiatedBy = "ADMIN",
            initiatedByUserId = actor.id,
        )
        outboxService.publish(DomainEvent.BookingConfirmed(booking.id!!, notificationData))

        auditService.log(
            "ADMIN_CONFIRM_BOOKING", actor.id, "BOOKING", bookingId.toString(),
            """{"oldStatus":"${oldStatus.name}","newStatus":"CONFIRMED","reason":"$trimmedReason"}""",
        )
        meterRegistry.counter("admin.booking.confirm", "oldStatus", oldStatus.name).increment()

        return AdminBookingActionResult(
            booking = buildDto(booking),
            oldStatus = oldStatus.name,
            newStatus = BookingStatus.CONFIRMED.name,
            action = "ADMIN_CONFIRM",
            changed = true,
            paymentOutcome = null,
            promoOutcome = null,
        )
    }

    @Transactional
    fun adminCompleteBooking(bookingId: UUID, reason: String, actor: User): AdminBookingActionResult {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        val oldStatus = booking.status

        // Idempotent: already completed
        if (oldStatus == BookingStatus.COMPLETED) {
            meterRegistry.counter("admin.booking.complete", "idempotent", "true").increment()
            return AdminBookingActionResult(
                booking = buildDto(booking),
                oldStatus = oldStatus.name,
                newStatus = oldStatus.name,
                action = "ADMIN_COMPLETE",
                changed = false,
                paymentOutcome = null,
                promoOutcome = null,
            )
        }

        val allowedFrom = setOf(BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED)
        if (oldStatus !in allowedFrom) {
            throw BusinessRuleException(
                "Cannot complete a booking with status $oldStatus",
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_COMPLETE",
                    "allowedFrom" to allowedFrom.joinToString(",") { it.name }),
            )
        }

        val trimmedReason = reason.trim()
        booking.status = BookingStatus.COMPLETED
        booking.completedAt = Instant.now(clock)
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        // Verify payment state — warn but don't block
        val payment = paymentService.findByBookingId(booking.id!!)
        val paymentInconsistent = payment != null && payment.status !in listOf(
            PaymentStatus.CAPTURED, PaymentStatus.CANCELED,
        )
        if (paymentInconsistent) {
            log.warn("Admin complete booking {} with inconsistent payment status: {}", bookingId, payment?.status)
        }

        var promoOutcome: String? = null
        if (booking.promoCode != null) {
            promoCodeService.markConsumed(booking.id!!)
            promoOutcome = "CONSUMED"
        }

        val notificationData = booking.toNotificationData().copy(
            initiatedBy = "ADMIN",
            initiatedByUserId = actor.id,
        )
        outboxService.publish(DomainEvent.BookingCompleted(booking.id!!, notificationData))

        auditService.log(
            "ADMIN_COMPLETE_BOOKING", actor.id, "BOOKING", bookingId.toString(),
            """{"oldStatus":"${oldStatus.name}","newStatus":"COMPLETED","reason":"$trimmedReason","paymentInconsistent":$paymentInconsistent}""",
        )
        meterRegistry.counter("admin.booking.complete", "idempotent", "false").increment()

        return AdminBookingActionResult(
            booking = buildDto(booking),
            oldStatus = oldStatus.name,
            newStatus = BookingStatus.COMPLETED.name,
            action = "ADMIN_COMPLETE",
            changed = true,
            paymentOutcome = if (paymentInconsistent) "WARNING_INCONSISTENT" else null,
            promoOutcome = promoOutcome,
        )
    }

    @Transactional
    fun adminMarkNoShow(bookingId: UUID, reason: String, actor: User): AdminBookingActionResult {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        val oldStatus = booking.status

        // Idempotent: already NO_SHOW
        if (oldStatus == BookingStatus.NO_SHOW) {
            meterRegistry.counter("admin.booking.no_show", "idempotent", "true").increment()
            return AdminBookingActionResult(
                booking = buildDto(booking),
                oldStatus = oldStatus.name,
                newStatus = oldStatus.name,
                action = "ADMIN_NO_SHOW",
                changed = false,
                paymentOutcome = null,
                promoOutcome = null,
            )
        }

        if (oldStatus != BookingStatus.CONFIRMED) {
            throw BusinessRuleException(
                "Cannot mark no-show for a booking with status $oldStatus",
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_NO_SHOW", "allowedFrom" to "CONFIRMED"),
            )
        }

        val trimmedReason = reason.trim()
        booking.status = BookingStatus.NO_SHOW
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        val paymentAction = paymentService.resolveNoShowAction(booking)
        paymentService.executePaymentAction(booking.id!!, paymentAction)
        val paymentOutcome = paymentAction::class.simpleName

        var promoOutcome: String? = null
        if (booking.promoCode != null) {
            promoCodeService.markConsumed(booking.id!!)
            promoOutcome = "CONSUMED"
        }

        val notificationData = booking.toNotificationData().copy(
            initiatedBy = "ADMIN",
            initiatedByUserId = actor.id,
        )
        outboxService.publish(DomainEvent.BookingNoShow(booking.id!!, notificationData))

        auditService.log(
            "ADMIN_NO_SHOW_BOOKING", actor.id, "BOOKING", bookingId.toString(),
            """{"oldStatus":"${oldStatus.name}","newStatus":"NO_SHOW","reason":"$trimmedReason","paymentOutcome":"$paymentOutcome"}""",
        )
        meterRegistry.counter("admin.booking.no_show", "idempotent", "false").increment()

        return AdminBookingActionResult(
            booking = buildDto(booking),
            oldStatus = oldStatus.name,
            newStatus = BookingStatus.NO_SHOW.name,
            action = "ADMIN_NO_SHOW",
            changed = true,
            paymentOutcome = paymentOutcome,
            promoOutcome = promoOutcome,
        )
    }

    fun getAdminBookingDetail(bookingId: UUID): AdminBookingDetailDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        val payment = paymentService.findByBookingId(booking.id!!)

        return AdminBookingDetailDto(
            booking = buildDto(booking, paymentStatus = payment?.status),
            paymentStatus = payment?.status?.name,
            paymentMode = booking.paymentMode.name,
            promoCode = booking.promoCode?.code,
            discountAmountKopecks = booking.discountAmountKopecks,
            rescheduleCount = booking.rescheduleCount,
            cancelledBy = booking.cancelledBy?.name,
            isLateCancellation = booking.isLateCancellation,
        )
    }

    fun getAvailableSlots(masterId: UUID, date: LocalDate, serviceIds: List<UUID>, variantId: UUID? = null): List<SlotDto> {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }

        val bundle = serviceBundleResolver.resolveForSlots(serviceIds, master.id!!, variantId = variantId)

        val zone = resolveZone(master.timezone)
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val existingBookings = bookingRepository.findNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED
        )

        val schedules = masterScheduleRepository.findAllByMasterId(master.id!!)
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        val blocks = timeBlockRepository.findOverlappingRange(master.id!!, dayStart, dayEnd)

        val ctx = SlotEngine.SlotSearchContext(
            zone = zone,
            now = Instant.now(clock),
            durationSeconds = bundle.totalDurationSeconds,
            bufferSeconds = master.bufferMinutes * 60L,
            vacationStart = master.vacationStart,
            vacationEnd = master.vacationEnd,
            schedulesByDow = schedules.groupBy { it.dayOfWeek }
                .mapValues { (_, v) -> v.map { com.qleex.masters.TimeWindow(it.startTime, it.endTime) } },
            exceptionsByDate = if (exception != null) mapOf(date to exception) else emptyMap(),
            bookings = existingBookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
            timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) },
        )

        return slotEngine.findSlotsForDay(ctx, date)
    }

    private fun buildDto(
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

        val avgRating = reviewRepository.averageRatingByMasterId(booking.master.id!!)
        val reviewCount = reviewRepository.countByMasterId(booking.master.id!!)
        val badges = MasterBadgeService.buildBadges(avgRating, reviewCount)

        val minRescheduleAt = now.plus(booking.master.minAdvanceMinutes.toLong(), ChronoUnit.MINUTES)
        val rescheduleBlockedReason = when {
            !isActive -> RescheduleBlockedReason.BOOKING_NOT_ACTIVE
            !now.isBefore(booking.startsAt) -> RescheduleBlockedReason.PAST_START_TIME
            booking.startsAt.isBefore(minRescheduleAt) -> RescheduleBlockedReason.TOO_SOON
            booking.rescheduleCount >= MAX_RESCHEDULES -> RescheduleBlockedReason.MAX_RESCHEDULES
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
            maxReschedules = MAX_RESCHEDULES,
            remainingReschedules = (MAX_RESCHEDULES - booking.rescheduleCount).coerceAtLeast(0),
        )

        val servicesDto = if (serviceItems.isNotEmpty()) {
            serviceItems.map {
                BookingServiceItemDto(
                    serviceId = it.service?.id,
                    title = it.serviceName,
                    durationMinutes = it.durationMinutes,
                    price = it.priceKopecks / 100,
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
                    price = booking.service.priceKopecks / 100,
                )
            )
        }

        val promoDto = if (booking.promoCode != null && booking.discountAmountKopecks > 0) {
            BookingPromoDto(
                code = booking.promoCode!!.code,
                discountRubles = booking.discountAmountKopecks / 100,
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
        )
    }

    private fun formatCancelDeadline(deadline: Instant, timezone: String): String {
        val zone = try { ZoneId.of(timezone) } catch (_: Exception) { ZoneOffset.UTC }
        return cancelDateFormatter.withZone(zone).format(deadline)
    }

    private fun validateWithinSchedule(master: com.qleex.masters.entity.MasterProfile, startsAt: Instant, endsAt: Instant) {
        val zone = resolveZone(master.timezone)
        val date = startsAt.atZone(zone).toLocalDate()
        val slotTime = startsAt.atZone(zone).toLocalTime()
        val slotEndTime = endsAt.atZone(zone).toLocalTime()

        val customDayOfWeek = DayOfWeek.valueOf(date.dayOfWeek.name)
        val weeklySchedules = masterScheduleRepository.findAllByMasterIdAndDayOfWeek(master.id!!, customDayOfWeek)
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        val availability = resolveDayAvailability(master, date, weeklySchedules, exception)

        if (!availability.available) {
            val message = when (availability.closedReason) {
                ClosedReason.VACATION -> "Master is on vacation on this date"
                ClosedReason.DAY_OFF -> "Master has a day off on this date"
                ClosedReason.NO_SCHEDULE -> "Selected time is outside the master's working hours"
                null -> "Selected time is outside the master's working hours"
            }
            throw BusinessRuleException(message)
        }

        val withinWindow = availability.windows.any { w ->
            !slotTime.isBefore(w.start) && !slotEndTime.isAfter(w.end)
        }
        if (!withinWindow) {
            throw BusinessRuleException("Selected time is outside the master's working hours")
        }
    }

    private fun checkNoOverlap(master: com.qleex.masters.entity.MasterProfile, startsAt: Instant, endsAt: Instant) {
        val zone = resolveZone(master.timezone)
        val date = startsAt.atZone(zone).toLocalDate()
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val existing = bookingRepository.findNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED
        )
        val bufferSeconds = master.bufferMinutes * 60L
        val overlaps = existing.any { b ->
            b.startsAt < endsAt && b.endsAt.plusSeconds(bufferSeconds) > startsAt
        }
        if (overlaps) throw BusinessRuleException("The selected time slot is already taken")
        if (timeBlockRepository.existsOverlapping(master.id!!, startsAt, endsAt)) {
            throw BusinessRuleException("Это время заблокировано мастером")
        }
    }

    private fun resolveZone(timezone: String): ZoneId =
        try {
            ZoneId.of(timezone)
        } catch (e: java.time.DateTimeException) {
            log.error("Invalid timezone in master profile: {}", timezone)
            throw BusinessRuleException("Master has invalid timezone configuration")
        }

    private fun toCountMap(rows: List<ClientCountProjection>): Map<UUID, Long> =
        rows.associate { it.getClientId() to it.getCount() }

    private fun computeRiskLevel(hasNoShowFlag: Boolean, hasLateCancelFlag: Boolean): String = when {
        hasNoShowFlag && hasLateCancelFlag -> "HIGH"
        hasNoShowFlag || hasLateCancelFlag -> "MEDIUM"
        else -> "NONE"
    }

    private fun buildClientDto(
        clientName: String?,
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
        val hasNoShowFlag = recentNoShows >= NO_SHOW_FLAG_THRESHOLD
        val hasLateCancelFlag = lateCancellations >= LATE_CANCEL_FLAG_THRESHOLD
        val riskLevel = computeRiskLevel(hasNoShowFlag, hasLateCancelFlag)

        val signals = buildList {
            if (!hasNoShowFlag && !hasLateCancelFlag) {
                if (completedWithMaster >= TRUSTED_REGULAR_THRESHOLD) add("trusted_regular")
                else if (completedWithMaster >= RETURNING_CLIENT_THRESHOLD) add("returning_client")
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

    private fun batchClientDtos(bookings: List<Booking>, masterId: UUID): Map<UUID, BookingClientDto> {
        val clientIds = bookings.map { it.client.id!! }.distinct()
        if (clientIds.isEmpty()) return emptyMap()

        val now = Instant.now(clock)
        val noShowSince = now.minus(NO_SHOW_WINDOW_DAYS, ChronoUnit.DAYS)
        val lateCancelSince = now.minus(LATE_CANCEL_WINDOW_DAYS, ChronoUnit.DAYS)

        val noShowAllTimeMap = toCountMap(bookingRepository.countNoShowsByClientIds(clientIds))
        val recentNoShowMap = toCountMap(bookingRepository.countRecentNoShowsByClientIds(clientIds, noShowSince))
        val lateCancelMap = toCountMap(bookingRepository.countLateCancellationsByClientIdsSince(clientIds, lateCancelSince))
        val completedMap = toCountMap(bookingRepository.countCompletedByClientIdsAndMaster(clientIds, masterId))
        val clientNameMap = bookings.associate { it.client.id!! to it.client.name }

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

            buildClientDto(
                clientNameMap[cid],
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

    private fun getBookingOwnedByMaster(masterUser: User, bookingId: UUID): Booking {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")
        return booking
    }
}
