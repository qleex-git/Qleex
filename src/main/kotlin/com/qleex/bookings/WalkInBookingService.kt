package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.registration.RegistrationService
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.WalkInBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.StubClaimProperties
import com.qleex.clientnotes.StubClientFactory
import com.qleex.clientnotes.StubContactProperties
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.enums.MasterProfileType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * MASTER-initiated walk-in booking (the client is physically present).
 *
 * Distinct from [BookingService.createBooking] (the client online flow): it bypasses the
 * email / abuse-counter / lead-time guards (a walk-in is "now", and a phone-stub has no
 * email), identifies the client by an existing CRM id OR a phone (find-or-create a minimal
 * stub), and stamps `source = WALK_IN` / `status = CONFIRMED`. It KEEPS the slot-overlap
 * authority (`assertBookable` + the gist EXCLUDE) so a walk-in can't double-book.
 *
 * A phone-stub created here auto-promotes for free: a later real phone-OTP verify matches
 * the same `UserAuthIdentity(PHONE, +7…)` and reuses the User (the `Existing` branch in the
 * registration flow), inheriting this booking.
 */
@Service
class WalkInBookingService(
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonResourceRepository: com.qleex.salons.repository.SalonResourceRepository,
    private val serviceBundleResolver: ServiceBundleResolver,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val registrationService: RegistrationService,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val stubContactProperties: StubContactProperties,
    private val stubClaimProperties: StubClaimProperties,
    private val stubClientFactory: StubClientFactory,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** A walk-in may be logged at most this far in the past (e.g. a visit being recorded a
         *  few hours late). Prevents back-dating bookings to arbitrary historical dates. */
        const val PAST_WINDOW_HOURS = 12L
    }

    @Transactional
    fun createWalkIn(masterUser: User, dto: WalkInBookingDto): BookingDto {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master user not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id) { "master profile not persisted" }

        // Past-bound: a walk-in is the present, not history. Allow a short late-logging window
        // and forward scheduling within the master's normal horizon.
        val now = Instant.now(clock)
        if (dto.startsAt.isBefore(now.minus(PAST_WINDOW_HOURS, ChronoUnit.HOURS))) {
            throw BusinessRuleException("Запись «вживую» нельзя создать задним числом более чем на $PAST_WINDOW_HOURS ч")
        }
        if (dto.startsAt.isAfter(now.plus(master.maxAdvanceDays.toLong(), ChronoUnit.DAYS))) {
            throw BusinessRuleException("Слишком далеко вперёд для записи «вживую»")
        }

        val (client, stubCreated) = resolveClient(dto, masterId)

        val bundle = serviceBundleResolver.resolve(dto.serviceId, dto.additionalServiceIds, masterId)
        val service = bundle.services.first()
        val endsAt = dto.startsAt.plusSeconds(bundle.totalDurationSeconds)

        // T0.4 — salon walk-in: a SALON_OWNER may log a walk-in for one of their salon's masters.
        // Mirrors BookingService.createBooking: the booking stays on the owner's profile (already
        // `master`) and setting salon_master_id here (before the INSERT) is what makes the
        // no_salon_master_double_booking GIST fire atomically. Resolved BEFORE the slot assertion
        // because the calendar the walk-in occupies is the SALON MASTER's, not the owner's.
        // Ownership is validated so a master can never attach a salonMaster that isn't theirs.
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

        // V87 — optional resource (room/chair/equipment). Only a salon owner may pin one, and
        // only from their own salon. Set BEFORE the INSERT so no_resource_double_booking fires
        // atomically (same discipline as salon_master_id above).
        val salonResource = if (dto.salonResourceId != null && master.profileType == MasterProfileType.SALON_OWNER) {
            // Not-found / cross-tenant → 404 (NotFoundException), matching
            // SalonBookingService.setBookingResource and the codebase 404 convention — the SAME
            // missing-resource situation must not be a 409 on one write path and a 404 on the other.
            // «Неактивен» stays a 409 (it's a state, not a missing row).
            val r = salonResourceRepository.findById(dto.salonResourceId)
                .orElseThrow { NotFoundException("Ресурс не найден") }
            if (!r.isActive) throw BusinessRuleException("Ресурс неактивен")
            if (r.salon.owner.id != master.user.id) {
                throw NotFoundException("Ресурс не найден")
            }
            r
        } else {
            null
        }

        // Same slot authority as a normal booking — a walk-in cannot double-book the master.
        slotAvailabilityService.assertBookable(master, dto.startsAt, endsAt, salonMaster = salonMaster)

        val primaryResolved = bundle.resolvedItems.first()

        val booking = try {
            bookingRepository.saveAndFlush(
                Booking(
                    client = client,
                    master = master,
                    service = service,
                    startsAt = dto.startsAt,
                    endsAt = endsAt,
                    // A walk-in is confirmed by the master's action; they complete/no-show it later.
                    status = BookingStatus.CONFIRMED,
                    source = BookingSource.WALK_IN,
                    servicePriceSnapshotKopecks = bundle.totalPriceKopecks,
                    clientRequest = TextNormalizer.normalizeOrNull(dto.clientRequest, 500),
                    bookingNumber = bookingRepository.nextBookingNumber(),
                    variant = primaryResolved.variant,
                    variantNameSnapshot = primaryResolved.variant?.name,
                ).also {
                    it.salonMaster = salonMaster
                    it.salonResource = salonResource
                }
            )
        } catch (ex: DataIntegrityViolationException) {
            if (BookingConstraintHelper.isOverlapViolation(ex)) {
                throw BusinessRuleException("Это время уже занято. Попробуйте другой слот")
            }
            // V66 race: a concurrent walk-in just created the same master+phone stub (the deferred stub
            // INSERT flushes here). The unique index prevented a split client history; surface a
            // retryable 409 — the retry finds the now-committed stub and reuses it.
            if (BookingConstraintHelper.isStubPhoneRaceViolation(ex)) {
                throw BusinessRuleException("Клиент с этим телефоном только что добавлен — повторите")
            }
            throw ex
        }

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

        meterRegistry.counter("bookings.walkin_created", "stub", stubCreated.toString()).increment()
        val bookingId = requireNotNull(booking.id) { "persisted booking has no id" }

        // Audit the walk-in (and any stub creation) — the cross-account-safety trail. We log the
        // client id + whether a stub was created, NOT the raw phone (PII minimisation).
        auditService.log(
            "BOOKING_WALK_IN_CREATED", masterUser.id, "BOOKING", bookingId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "clientId" to client.id,
                    "stubCreated" to stubCreated,
                    "serviceId" to dto.serviceId,
                    "startsAt" to dto.startsAt,
                    "source" to BookingSource.WALK_IN.name,
                ),
            ),
        )

        // NOTE: no BookingCreated outbox event is published. A walk-in is the master's own
        // action (a self "new booking" push would be noise) and the client is typically an
        // unconsented phone-stub with no channel. `notifyClient` is accepted for forward-compat
        // but client confirmation (consent-gated, TRANSACTIONAL_UNTRACKED) is a deliberate
        // fast-follow; the booking surfaces on the calendar via refetch regardless.
        return bookingReadEnrichmentService.assembleDto(booking)
    }

    /** Resolve the booking's client: an existing CRM user, or a find-or-create phone-stub. */
    private fun resolveClient(dto: WalkInBookingDto, masterId: UUID): Pair<User, Boolean> {
        // Exactly one of clientId / clientPhone — never silently prefer one and drop the other.
        if (dto.clientId != null && !dto.clientPhone.isNullOrBlank()) {
            throw BusinessRuleException("Укажите либо клиента из списка, либо телефон — не оба сразу")
        }
        dto.clientId?.let { id ->
            val user = userRepository.findById(id).orElseThrow { NotFoundException("Клиент не найден") }
            // Ownership gate: a `clientId` may only reference an EXISTING client of this master
            // (the picker only shows the master's own clients). A genuinely new client comes in via
            // the phone path. Without this, a master could link an arbitrary user id to their booking.
            if (!bookingRepository.existsByMasterIdAndClientId(masterId, requireNotNull(user.id))) {
                throw NotFoundException("Клиент не найден")
            }
            return user to false
        }
        val normalizedName = TextNormalizer.normalizeOrNull(dto.clientName, 120)
        val rawPhone = dto.clientPhone?.takeIf { it.isNotBlank() }

        // Phone path. Two shapes depending on the T2.4 stub-claim flag:
        if (rawPhone != null) {
            val normalized = PhoneNormalizer.normalize(rawPhone) // throws OTP_INVALID_IDENTIFIER on a bad number

            if (stubClaimProperties.enabled) {
                // T2.4 — claim-on-confirm model. Don't pre-create an auto-login account; instead:
                //  1) if this number is ALREADY a registered Qleex user, attach the booking to them
                //     directly (it surfaces for them with no banner — they're already on the platform);
                //  2) else if this master already has a live phone-stub for the number, reuse it (a
                //     second walk-in for the same unregistered client must not split their CRM history);
                //  3) else create a fresh phone-bearing STUB (no auth identity). When the real owner
                //     later registers with this number they're a genuinely new user who gets the
                //     "Вы [имя]?" plate and, on confirm, claims these bookings (StubClaimService).
                val registered = userAuthIdentityRepository
                    .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, normalized, AccountContext.CLIENT)
                    ?.user
                if (registered != null) return registered to false

                val existingStub = userRepository
                    .findFirstByCreatedByMasterIdAndStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(
                        masterId, normalized, com.qleex.users.enums.ContactKind.STUB,
                    )
                if (existingStub != null) return existingStub to false

                return stubClientFactory.createPhoneStub(masterId, normalizedName, normalized) to true
            }

            // Legacy (flag OFF) — promotable PHONE identity (REGISTERED). A later real phone-OTP login
            // matches the same identity and reuses the user, inheriting this booking (transparent, no
            // banner). Unchanged pre-T2.4 behaviour.
            val (user, isNew) = registrationService.findOrCreateUser(AuthProvider.PHONE, normalized, AccountContext.CLIENT)
            // Name only a brand-new stub (never overwrite a real registered user's name with a
            // master-typed label — that would be a cross-account write on a mistyped number).
            // Normalise like clientRequest (collapse whitespace, strip control/bidi chars, cap length).
            if (isNew && normalizedName != null) {
                user.name = normalizedName
                userRepository.save(user)
            }
            return user to isNew
        }

        // Name-only path (T1.1, flag-gated): a STUB user with no auth identity — can't sign in,
        // excluded from analytics/admin counters, promotable later (add a phone) or merged into a
        // real user. Off by default → without the flag a walk-in still requires a phone / clientId.
        if (normalizedName != null) {
            if (!stubContactProperties.enabled) {
                throw BusinessRuleException("Укажите телефон клиента или выберите из списка")
            }
            return stubClientFactory.createNameOnlyStub(masterId, normalizedName) to true
        }

        throw BusinessRuleException("Укажите телефон клиента, имя или выберите из списка")
    }
}
