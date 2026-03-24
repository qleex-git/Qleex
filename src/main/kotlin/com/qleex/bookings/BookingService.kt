package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.BookingDto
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
import com.qleex.giftcards.entity.GiftCardUsage
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.DepositOptions
import com.qleex.payments.InitiateDepositResult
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

}
