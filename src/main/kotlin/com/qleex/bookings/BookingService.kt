package com.qleex.bookings

import com.qleex.admin.dto.AdminBookingActionResult
import com.qleex.audit.AuditService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.dto.ReschedulePaymentAction
import com.qleex.bookings.dto.RescheduleResultDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.intent.BookingIntentService
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.common.response.ErrorCode
import com.qleex.giftcards.entity.GiftCardUsage
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.DepositOptions
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentService
import com.qleex.payments.TipOptions
import com.qleex.payments.dto.CreateTipDto
import com.qleex.payments.dto.TipResultDto
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.PromoCodeService
import com.qleex.subscriptions.SubscriptionService
import com.qleex.users.entity.User
import com.qleex.waitlist.WaitlistService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class BookingService(
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val outboxService: OutboxService,
    private val paymentService: PaymentService,
    private val subscriptionService: SubscriptionService,
    private val promoCodeService: PromoCodeService,
    private val auditService: AuditService,
    private val recurringBookingService: RecurringBookingService,
    private val serviceBundleResolver: ServiceBundleResolver,
    private val bookingServiceItemRepository: BookingServiceItemRepository,
    private val waitlistService: WaitlistService,
    private val bookingFundingResolver: BookingFundingResolver,
    private val bookingFundingReversalService: BookingFundingReversalService,
    private val giftCardService: com.qleex.giftcards.GiftCardService,
    private val giftCardUsageRepository: com.qleex.giftcards.repository.GiftCardUsageRepository,
    private val packageService: com.qleex.packages.PackageService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val bookingIntentService: BookingIntentService,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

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

        slotAvailabilityService.assertBookable(master, dto.startsAt, endsAt)

        val autoConfirm = shouldAutoConfirm(service, master.id!!)

        // Resolve payment mode
        val paymentMode = dto.paymentMode ?: com.qleex.payments.enums.PaymentMode.DEPOSIT_PLUS_CASH
        if (paymentMode == com.qleex.payments.enums.PaymentMode.FULL_CARD && !paymentFlowProperties.fullCardEnabled) {
            throw BusinessRuleException("Full card payment is not yet available")
        }

        // Validate promo + FULL_CARD requirement
        if (dto.promoCode != null && paymentMode != com.qleex.payments.enums.PaymentMode.FULL_CARD) {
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

        val bookingDate = dto.startsAt.atZone(ZoneId.of(master.timezone)).toLocalDate()
        waitlistService.markBookedIfMatching(client.id!!, master.id!!, service.id!!, bookingDate, booking.id!!)

        return bookingReadEnrichmentService.assembleDto(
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

        return bookingReadEnrichmentService.assembleDto(booking)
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

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    @Transactional
    fun completeBooking(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")

        if (booking.status == BookingStatus.COMPLETED) return bookingReadEnrichmentService.assembleDto(booking) // idempotent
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

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    @Transactional
    fun markNoShow(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")

        if (booking.status == BookingStatus.NO_SHOW) return bookingReadEnrichmentService.assembleDto(booking) // idempotent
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

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    @Transactional
    fun markClientArrived(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")

        // Idempotent
        if (booking.status == BookingStatus.CLIENT_ARRIVED) return bookingReadEnrichmentService.assembleDto(booking)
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

        return bookingReadEnrichmentService.assembleDto(booking)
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

        return bookingReadEnrichmentService.assembleDto(booking)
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
        slotAvailabilityService.assertBookable(master, dto.startsAt, endsAt)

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
            newBooking = bookingReadEnrichmentService.assembleDto(newBooking, depositConfirmationUrl = depositResult.confirmationUrl),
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
            booking = bookingReadEnrichmentService.assembleDto(booking),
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
            booking = bookingReadEnrichmentService.assembleDto(booking),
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
                booking = bookingReadEnrichmentService.assembleDto(booking),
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
            booking = bookingReadEnrichmentService.assembleDto(booking),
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
                booking = bookingReadEnrichmentService.assembleDto(booking),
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
            booking = bookingReadEnrichmentService.assembleDto(booking),
            oldStatus = oldStatus.name,
            newStatus = BookingStatus.NO_SHOW.name,
            action = "ADMIN_NO_SHOW",
            changed = true,
            paymentOutcome = paymentOutcome,
            promoOutcome = promoOutcome,
        )
    }

    private fun getBookingOwnedByMaster(masterUser: User, bookingId: UUID): Booking {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Booking not found")
        return booking
    }
}
