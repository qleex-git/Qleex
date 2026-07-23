package com.qleex.bookings

import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.intent.BookingIntentService
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.giftcards.entity.GiftCardUsage
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.MasterProfileType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.notifications.email.EmailVerificationGuard
import com.qleex.payments.DepositOptions
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
import com.qleex.promo.PromoCodeService
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.users.entity.User
import com.qleex.waitlist.WaitlistService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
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
    private val paymentCreationService: PaymentCreationService,
    private val promoCodeService: PromoCodeService,
    private val recurringBookingService: RecurringBookingService,
    private val serviceBundleResolver: ServiceBundleResolver,
    private val waitlistService: WaitlistService,
    private val bookingFundingResolver: BookingFundingResolver,
    private val giftCardService: com.qleex.giftcards.GiftCardService,
    private val giftCardUsageRepository: com.qleex.giftcards.repository.GiftCardUsageRepository,
    private val packageService: com.qleex.packages.PackageService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val paymentsFlag: com.qleex.payments.PaymentsFeatureFlag,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val bookingIntentService: BookingIntentService,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val salonMasterRepository: SalonMasterRepository,
    private val emailVerificationGuard: EmailVerificationGuard,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    // Last + defaulted: Spring injects the configured bean (a Kotlin default is
    // only used when no matching bean exists), and existing positional test
    // constructions that end at `clock` stay valid.
    private val catalogProperties: com.qleex.masters.MasterCatalogProperties = com.qleex.masters.MasterCatalogProperties(),
    // Trailing-default (Spring injects the @Service; positional test constructions ending at clock /
    // catalogProperties stay valid). Credits a win-back reminder when its client books (non-fatal).
    private val rebookAttributionService: com.qleex.retention.RebookAttributionService? = null,
    // «Чёрный список» (V88). Trailing-nullable so older test constructions compile; when present,
    // a client blocked by this master cannot self-book online (walk-ins are unaffected).
    private val clientBlockRepository: com.qleex.clientnotes.ClientBlockRepository? = null,
    // Trailing-default (same rationale as above). feature #13 — anti-burnout daily-cap reject
    // on the client booking path. Null in older positional test constructions = cap not enforced
    // (equivalent to no cap); Spring always injects the @Component in prod.
    private val bookingDailyCapGuard: BookingDailyCapGuard? = null,
    // Trailing-default (same rationale). feature #1 «Депозит по риску» — deterministic client-reliability
    // deposit decision (own flag, default OFF). Null in older positional test constructions / when the
    // feature is off → the booking keeps the flat depositPercent.
    private val depositRiskService: com.qleex.deposit.DepositRiskService? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Booking sources a client may legitimately self-report on POST /app/bookings. The rest
         *  (REBOOK/RECURRING/SALON/GIFT_CARD) are assigned server-side by their own flows. */
        val CLIENT_SETTABLE_SOURCES = setOf(BookingSource.DIRECT, BookingSource.SEARCH, BookingSource.FAVORITE, BookingSource.SHARED)
        const val MIN_LEAD_TIME_MINUTES = 30L
        const val MAX_LATE_CANCELLATIONS = 3
        const val LATE_CANCELLATION_WINDOW_DAYS = 7L
        const val MAX_NO_SHOWS = 3
        const val NO_SHOW_BLOCK_WINDOW_DAYS = 30L
        const val NO_SHOW_FLAG_THRESHOLD = 2
        const val LATE_CANCEL_FLAG_THRESHOLD = 3
        const val LATE_CANCEL_WINDOW_DAYS = 90L
        const val NO_SHOW_WINDOW_DAYS = 365L
        const val RETURNING_CLIENT_THRESHOLD = 1
        const val TRUSTED_REGULAR_THRESHOLD = 3
        const val MAX_RESCHEDULES = 2
    }

    private fun shouldAutoConfirm(service: MasterService): Boolean = service.autoConfirm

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
    fun createBooking(client: User, dto: CreateBookingDto, clientIp: String? = null, userAgent: String? = null): BookingDto {
        val clientId = requireNotNull(client.id) { "User must be persisted before creating a booking" }

        // Client-account gate: only an ACTIVE client may create a NEW booking. JwtAuthFilter
        // already rejects SUSPENDED / BANNED / DELETED at the edge; this ALSO covers
        // PENDING_DELETION — a client in the 30-day deletion grace window keeps read access but
        // must NOT take on new commitments (they, and the master, would be left with a booking
        // that evaporates on finalisation). Defense-in-depth for the edge-blocked statuses too.
        if (client.status != com.qleex.users.enums.UserStatus.ACTIVE) {
            throw BusinessRuleException("Запись недоступна: ваш аккаунт неактивен")
        }

        // Email-required guard (PR-6). No-op when app.email.required-for-booking.enabled=false
        // (PR-6 ship default) — pays one cohort-gate hash check on cohort=0 cases.
        // When in-cohort and email missing or suppressed, throws BusinessRuleException with
        // EMAIL_REQUIRED_FOR_BOOKING + CTA payload — short-circuits before any of the expensive
        // late-cancel / no-show / master / slot lookups below.
        emailVerificationGuard.requireForBooking(client)

        val since = Instant.now(clock).minus(LATE_CANCELLATION_WINDOW_DAYS, ChronoUnit.DAYS)
        val count = bookingRepository.countLateCancellationsByClientSince(clientId, since)
        if (count >= MAX_LATE_CANCELLATIONS) {
            throw BusinessRuleException("Запись временно недоступна из-за частых поздних отмен")
        }

        val noShowSince = Instant.now(clock).minus(NO_SHOW_BLOCK_WINDOW_DAYS, ChronoUnit.DAYS)
        val noShowCount = bookingRepository.countNoShowsByClientSince(clientId, noShowSince)
        if (noShowCount >= MAX_NO_SHOWS) {
            throw BusinessRuleException("Запись временно недоступна из-за частых неявок")
        }

        val master = masterProfileRepository.findById(dto.masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        if (!master.isActive) throw BusinessRuleException("Мастер неактивен")
        if (master.user.status != com.qleex.users.enums.UserStatus.ACTIVE) {
            throw BusinessRuleException("Мастер недоступен для записи")
        }
        // A BLOCKED (banned), REJECTED (profile failed review) or PAUSED (admin soft-hide) master
        // must NOT receive new bookings, even by direct id — a link bookmarked while they were live
        // could still reach here. NotFound, to match their catalog invisibility. PAUSED keeps its
        // EXISTING bookings (they are not cancelled on pause) but takes no NEW ones. DRAFT / PENDING
        // are legitimate masters mid-setup / review (their id isn't leaked by any public surface) and
        // stay bookable by direct link.
        if (master.moderationStatus == com.qleex.masters.enums.MasterModerationStatus.BLOCKED ||
            master.moderationStatus == com.qleex.masters.enums.MasterModerationStatus.REJECTED ||
            master.moderationStatus == com.qleex.masters.enums.MasterModerationStatus.PAUSED
        ) {
            throw NotFoundException("Мастер не найден")
        }
        // Tax-visibility gate (ЗоЗПП ст.10): when enforcement is on, a master who
        // hasn't declared their tax form is hidden from the catalog/detail/slots —
        // mirror that here so they can't be booked directly by id either (the
        // pre-booking disclosure the catalog gate exists for). NotFound, not a
        // business rule, to match the master's catalog invisibility.
        if (catalogProperties.requireTaxDeclaration &&
            master.taxStatus == com.qleex.masters.enums.TaxStatus.NOT_SET
        ) {
            throw NotFoundException("Мастер не найден")
        }

        // «Чёрный список» (V88): a client this master has blocked cannot self-book online.
        // Placed after the moderation gates and before slot work — a blocked client gets a clear
        // refusal, not a silent failure. Walk-ins bypass this path entirely (master's own action).
        if (clientBlockRepository?.existsByMasterIdAndClientId(master.id!!, clientId) == true) {
            throw BusinessRuleException("Запись к этому мастеру недоступна")
        }

        validateBookingLeadTime(dto.startsAt, master)

        // Multi-service: resolve bundle (validates all services)
        if (dto.recurring != null && !dto.additionalServiceIds.isNullOrEmpty()) {
            throw BusinessRuleException("Запись с несколькими услугами не поддерживается для периодических серий")
        }
        val bundle = serviceBundleResolver.resolve(
            dto.serviceId, dto.additionalServiceIds, master.id!!,
            variantId = dto.variantId, additionalVariantIds = dto.additionalVariantIds,
        )
        val service = bundle.services.first() // primary — for Booking.service FK

        val endsAt = dto.startsAt.plusSeconds(bundle.totalDurationSeconds)

        // Resolve+validate the salon master BEFORE the slot assertion (it used to sit just
        // above the INSERT): a booking taken for a salon master occupies the SALON MASTER's
        // calendar, so assertBookable has to be told whose calendar to validate. Resolving it
        // here also keeps the row hitting the DB with salon_master_id already set, which is
        // what makes the V23 `no_salon_master_double_booking` EXCLUDE GIST fire atomically
        // with the first INSERT — no race window between an INSERT with NULL salon_master_id
        // and a follow-up UPDATE that sets it.
        // Ownership is validated so a client can never attach a salonMaster of another salon.
        val salonMaster = if (dto.salonMasterId != null && master.profileType == MasterProfileType.SALON_OWNER) {
            val sm = salonMasterRepository.findById(dto.salonMasterId)
                .orElseThrow { BusinessRuleException("Мастер салона не найден") }
            if (!sm.isActive) throw BusinessRuleException("Мастер салона неактивен")
            if (sm.salon.owner.id != master.user.id) {
                throw BusinessRuleException("Мастер салона не принадлежит вашему салону")
            }
            sm
        } else {
            null
        }

        slotAvailabilityService.assertBookable(master, dto.startsAt, endsAt, salonMaster = salonMaster)
        // feature #13 — anti-burnout daily cap (client shield). Fail fast before any payment work.
        bookingDailyCapGuard?.assertWithinDailyCap(master, dto.startsAt)

        val autoConfirm = shouldAutoConfirm(service)

        // Resolve payment mode
        val paymentsEnabled = paymentsFlag.isEnabled
        val paymentMode = if (paymentsEnabled) {
            (dto.paymentMode ?: com.qleex.payments.enums.PaymentMode.DEPOSIT_PLUS_CASH).also { mode ->
                if (mode == com.qleex.payments.enums.PaymentMode.FULL_CARD && !paymentFlowProperties.fullCardEnabled) {
                    throw BusinessRuleException("Полная оплата картой пока недоступна")
                }
            }
        } else {
            com.qleex.payments.enums.PaymentMode.DEPOSIT_PLUS_CASH
        }

        if (paymentsEnabled) {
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
                throw BusinessRuleException("Промокоды не поддерживаются для периодических записей")
            }
        }

        val primaryResolved = bundle.resolvedItems.first()

        // feature #1 «Депозит по риску» — deterministic client-reliability decision (own flag; null
        // when off). Drives depositPercentSnapshot; the actual charge stays gated by paymentsEnabled.
        val depositRisk = depositRiskService?.evaluate(clientId, master.id!!, dto.startsAt)

        val booking = try {
            bookingRepository.saveAndFlush(
                Booking(
                    client = client,
                    master = master,
                    service = service,
                    startsAt = dto.startsAt,
                    endsAt = endsAt,
                    status = if (autoConfirm) BookingStatus.CONFIRMED else BookingStatus.PENDING,
                    // Channel attribution. Only client-observable entry points are trustable from the
                    // request body; REBOOK/RECURRING/SALON are set server-side by their own flows, so a
                    // client supplying them is ignored (would otherwise corrupt the source breakdown).
                    // GIFT_CARD only when a gift card is actually applied (payments on) — never attribute
                    // GIFT_CARD to a booking where the code was ignored offline.
                    source = dto.source?.takeIf { it in CLIENT_SETTABLE_SOURCES }
                        ?: if (paymentsEnabled && dto.giftCardCode != null) BookingSource.GIFT_CARD else BookingSource.DIRECT,
                    paymentMode = paymentMode,
                    servicePriceSnapshotKopecks = bundle.totalPriceKopecks,
                    // Risk-based % when the engine ran (harmless when payments off — nothing charges),
                    // else the flat policy %. The 3 risk columns below record the decision basis.
                    depositPercentSnapshot = depositRisk?.recommendedDepositPercent ?: paymentFlowProperties.depositPercent,
                    riskLevel = depositRisk?.riskLevel,
                    depositRequired = depositRisk?.depositRequired,
                    recommendedDepositPercent = depositRisk?.recommendedDepositPercent,
                    clientRequest = TextNormalizer.normalizeOrNull(dto.clientRequest, 500),
                    bookingNumber = bookingRepository.nextBookingNumber(),
                    variant = primaryResolved.variant,
                    variantNameSnapshot = primaryResolved.variant?.name,
                ).also { it.salonMaster = salonMaster }
            )
        } catch (ex: DataIntegrityViolationException) {
            if (BookingConstraintHelper.isOverlapViolation(ex)) {
                // `conflict=SLOT_TAKEN` is a typed marker so callers (e.g. WaitlistClaimService's
                // retry loop) detect a lost gist race without brittle message-string matching.
                throw BusinessRuleException(
                    "Это время уже занято. Попробуйте другой слот",
                    details = mapOf("conflict" to "SLOT_TAKEN"),
                )
            }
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

        // Payment processing (skipped when payments disabled)
        val depositResult = if (paymentsEnabled) {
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

            when (funding) {
                is BookingFunding.StandardPayment -> {
                    val depositOptions = DepositOptions(
                        savedPaymentMethodId = dto.savedPaymentMethodId,
                        savePaymentMethod = dto.savePaymentMethod == true,
                        deviceId = dto.deviceId,
                        userId = client.id,
                        clientIp = clientIp,
                        userAgent = userAgent,
                    )
                    paymentCreationService.initiateDeposit(booking, depositOptions)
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
                        clientIp = clientIp,
                        userAgent = userAgent,
                    )
                    paymentCreationService.initiateDeposit(booking, depositOptions)
                }
                is BookingFunding.PackageSession -> {
                    packageService.consumeSession(funding.clientPackage.id!!, master.id!!, service.id!!)
                    booking.clientPackage = funding.clientPackage
                    bookingRepository.save(booking)
                    InitiateDepositResult(UUID.randomUUID(), null)
                }
            }
        } else {
            InitiateDepositResult(UUID.randomUUID(), null)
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
        }.onFailure { log.warn("Failed to convert booking intent for booking {}", booking.id, it) }

        val bookingDate = dto.startsAt.atZone(ZoneId.of(master.timezone)).toLocalDate()
        waitlistService.markBookedIfMatching(client.id!!, master.id!!, service.id!!, bookingDate, booking.id!!)

        // Credit a win-back reminder if one brought this client back (recovered-revenue attribution).
        runCatching {
            rebookAttributionService?.markConverted(client.id!!, master.id!!, booking.id!!)
        }.onFailure { log.warn("Failed to attribute rebook reminder for booking {}", booking.id, it) }

        return bookingReadEnrichmentService.assembleDto(
            booking,
            depositConfirmationUrl = depositResult.confirmationUrl,
            autopayCompleted = depositResult.autopayCompleted,
            requiresReconfirmation = depositResult.requiresReconfirmation,
            reconfirmationIntentId = depositResult.reconfirmationIntentId,
        )
    }

    /**
     * F29: Lock the booking row for the duration of the assignment so a
     * concurrent lifecycle transition (cancel/complete via `findByIdForUpdate`)
     * cannot lose this update — and vice versa, two concurrent
     * `assignSalonMaster` calls from the same admin's tabs can't race past
     * each other into a stale-read overwrite. The booking lifecycle paths
     * already serialize on `findByIdForUpdate`; this brings assignment
     * onto the same locking discipline.
     */
    @Transactional
    fun assignSalonMaster(user: User, bookingId: UUID, dto: com.qleex.bookings.dto.AssignSalonMasterDto): BookingDto {
        // PR-18 review-fix MED-1: use the JOIN-FETCH variant. The BOOKING_REASSIGNED
        // event payload (populated below) needs client.id, master.displayName,
        // master.timezone, service.name, salonMaster.displayName — all LAZY by
        // default. Without this fetch profile, accessing them after
        // findByIdForUpdate fires 4× extra SELECTs while holding the
        // pessimistic-write lock.
        val booking = bookingRepository.findByIdForUpdateWithEnrichment(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != user.id) throw NotFoundException("Запись не найдена")
        if (booking.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)) {
            throw BusinessRuleException("Назначение мастера доступно только для активных записей")
        }

        val oldSalonMasterId = booking.salonMaster?.id
        // PR-18 — snapshot the OLD salon-master display name before the
        // reassignment overwrites the field. The email handler uses this
        // value verbatim — capturing it here means the user-facing "moved
        // from X to Y" copy reflects the actual reassignment moment, even
        // if the SalonMaster.displayName is later edited.
        val oldSalonMasterName = booking.salonMaster?.displayName

        if (dto.salonMasterId != null) {
            val salonMaster = salonMasterRepository.findById(dto.salonMasterId)
                .orElseThrow { BusinessRuleException("Мастер салона не найден") }
            if (!salonMaster.isActive) throw BusinessRuleException("Мастер салона неактивен")
            if (salonMaster.salon.owner.id != user.id) {
                throw BusinessRuleException("Мастер салона не принадлежит вашему салону")
            }
            booking.salonMaster = salonMaster
        } else {
            booking.salonMaster = null
        }

        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        outboxService.publish(
            DomainEvent.BookingReassigned(
                aggregateId = booking.id!!,
                data = com.qleex.common.outbox.BookingReassignedEventData(
                    bookingId = booking.id!!,
                    oldSalonMasterId = oldSalonMasterId,
                    newSalonMasterId = dto.salonMasterId,
                    // PR-18 enriched fields for the email handler. Without
                    // these the @Async handler would need to re-load the
                    // booking aggregate post-commit, paying lazy-init pain
                    // for a slim payload.
                    clientId = booking.client.id,
                    masterDisplayName = booking.master.displayName,
                    masterTimezone = booking.master.timezone,
                    serviceName = booking.service.name,
                    startsAt = booking.startsAt,
                    oldSalonMasterName = oldSalonMasterName,
                    newSalonMasterName = booking.salonMaster?.displayName,
                ),
            ),
        )

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    fun getBookingEntity(user: User, bookingId: UUID): Booking {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.client.id != user.id && booking.master.user.id != user.id)
            throw NotFoundException("Запись не найдена")
        if (booking.status == BookingStatus.CANCELLED)
            throw BusinessRuleException("Экспорт календаря недоступен для отменённых записей")
        return booking
    }

    /**
     * F29: Same locking rationale as `assignSalonMaster` — note edits must
     * not lose against a concurrent cancel/complete that mutates the same
     * row, and a master double-tabbing the note field can't overwrite each
     * other's stale snapshots.
     */
    @Transactional
    fun updateBookingNote(user: User, bookingId: UUID, dto: com.qleex.clientnotes.dto.UpdateBookingNoteDto): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != user.id) throw NotFoundException("Запись не найдена")

        booking.masterNote = dto.note?.ifEmpty { null }
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        return bookingReadEnrichmentService.assembleDto(booking)
    }
}
