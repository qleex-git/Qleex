package com.qleex.bookings

import com.qleex.admin.dto.AdminBookingActionResult
import com.qleex.audit.AuditService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.policy.BookingLifecyclePolicy
import com.qleex.bookings.policy.TransitionActor
import com.qleex.bookings.policy.TransitionResult
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.response.ErrorCode
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.PaymentService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.PromoCodeService
import com.qleex.users.entity.User
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Application boundary for booking lifecycle transitions.
 *
 * **Owns**: All booking status transitions (confirm, cancel, complete, noShow, arrive)
 * for both user and admin actors. Uses [BookingLifecyclePolicy] as canonical transition engine.
 *
 * **Never**: Booking creation, read/query composition, reschedule, tip, slot validation.
 *
 * **Caller contract**: Controllers delegate lifecycle endpoints here. Schedulers that
 * auto-complete or auto-no-show should also use this service.
 *
 * **Idempotency**: AlreadyInState returns current DTO with zero side effects.
 * **Rejection**: Illegal transitions throw [BusinessRuleException] with zero side effects.
 */
@Service
class BookingLifecycleCommandService(
    private val bookingRepository: BookingRepository,
    private val paymentService: PaymentService,
    private val paymentQueryService: PaymentQueryService,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val promoCodeService: PromoCodeService,
    private val fundingReversalService: BookingFundingReversalService,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val bookingLifecyclePolicy: BookingLifecyclePolicy,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Moderation access gate for a MASTER acting on their own booking. A master whose
     * profile is [com.qleex.masters.enums.MasterModerationStatus.BLOCKED] loses access to
     * their ONLINE bookings (every [BookingSource] except [BookingSource.WALK_IN]) but keeps
     * full control over OFFLINE walk-ins. `booking.master` is the acting master's own profile
     * (ownership is verified by every caller before this runs), so we read its moderation
     * status directly. Throws [NotFoundException] — a blocked master must not even see the
     * online booking. Only BLOCKED triggers this; PAUSED/REJECTED/PENDING/DRAFT/APPROVED are
     * unaffected.
     */
    private fun assertMasterNotBarredFromBooking(booking: Booking) {
        if (booking.master.moderationStatus == com.qleex.masters.enums.MasterModerationStatus.BLOCKED &&
            booking.source != BookingSource.WALK_IN
        ) {
            throw NotFoundException("Бронь недоступна")
        }
    }

    @Transactional
    fun confirmBooking(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Запись не найдена")
        assertMasterNotBarredFromBooking(booking)

        val result = bookingLifecyclePolicy.validateTransition(booking.status, BookingStatus.CONFIRMED, TransitionActor.MASTER)
        when (result) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> return bookingReadEnrichmentService.assembleDto(booking)
            is TransitionResult.Rejected -> throw BusinessRuleException(result.reason, ErrorCode.BOOKING_INVALID_STATUS_TRANSITION)
        }

        booking.status = BookingStatus.CONFIRMED
        booking.updatedAt = Instant.now(clock)

        // Update running average response time (only manual confirmations)
        val responseMinutes = Duration.between(booking.createdAt, Instant.now(clock)).toMinutes().toDouble()
        val master = booking.master
        val newCount = master.confirmCount + 1
        master.avgResponseMinutes = ((master.avgResponseMinutes ?: 0.0) * master.confirmCount + responseMinutes) / newCount
        master.confirmCount = newCount

        bookingRepository.save(booking)
        outboxService.publish(DomainEvent.BookingConfirmed(booking.id!!, booking.toNotificationData()))

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    @Transactional
    fun cancelBooking(requestingUser: User, bookingId: UUID, dto: CancelBookingDto): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        val cancelledBy = when {
            booking.client.id == requestingUser.id -> CancelledBy.CLIENT
            booking.master.user.id == requestingUser.id -> CancelledBy.MASTER
            else -> throw AccessDeniedException("У вас нет прав для отмены этой записи")
        }

        // Moderation gate applies only to the MASTER cancel path — a BLOCKED master loses
        // access to online bookings; clients are unaffected.
        if (cancelledBy == CancelledBy.MASTER) assertMasterNotBarredFromBooking(booking)

        val actor = when (cancelledBy) {
            CancelledBy.CLIENT -> TransitionActor.CLIENT
            CancelledBy.MASTER -> TransitionActor.MASTER
            CancelledBy.SYSTEM -> TransitionActor.SYSTEM
        }
        val result = bookingLifecyclePolicy.validateTransition(booking.status, BookingStatus.CANCELLED, actor)
        when (result) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> return bookingReadEnrichmentService.assembleDto(booking)
            is TransitionResult.Rejected -> throw BusinessRuleException(result.reason, ErrorCode.BOOKING_INVALID_STATUS_TRANSITION)
        }

        booking.status = BookingStatus.CANCELLED
        booking.cancelledBy = cancelledBy
        booking.cancelReason = dto.reason

        val now = Instant.now(clock)
        val isLate = cancelledBy == CancelledBy.CLIENT &&
            Duration.between(now, booking.startsAt).toHours() < booking.master.cancellationWindowHours
        booking.isLateCancellation = isLate

        booking.cancelledAt = now
        booking.updatedAt = now
        bookingRepository.save(booking)

        fundingReversalService.reverseAll(booking, cancelledBy, isLate)

        outboxService.publish(DomainEvent.BookingCancelled(booking.id!!, booking.toNotificationData()))
        meterRegistry.counter("bookings.cancelled").increment()

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    @Transactional
    fun completeBooking(masterUser: User, bookingId: UUID): BookingDto {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Запись не найдена")
        assertMasterNotBarredFromBooking(booking)

        val result = bookingLifecyclePolicy.validateTransition(booking.status, BookingStatus.COMPLETED, TransitionActor.MASTER)
        when (result) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> return bookingReadEnrichmentService.assembleDto(booking)
            is TransitionResult.Rejected -> throw BusinessRuleException(result.reason, ErrorCode.BOOKING_INVALID_STATUS_TRANSITION)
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
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Запись не найдена")
        assertMasterNotBarredFromBooking(booking)

        val result = bookingLifecyclePolicy.validateTransition(booking.status, BookingStatus.NO_SHOW, TransitionActor.MASTER)
        when (result) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> return bookingReadEnrichmentService.assembleDto(booking)
            is TransitionResult.Rejected -> throw BusinessRuleException(result.reason, ErrorCode.BOOKING_INVALID_STATUS_TRANSITION)
        }

        val now = Instant.now(clock)
        booking.status = BookingStatus.NO_SHOW
        booking.updatedAt = now
        booking.noShowAt = now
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
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != masterUser.id) throw NotFoundException("Запись не найдена")

        val result = bookingLifecyclePolicy.validateTransition(booking.status, BookingStatus.CLIENT_ARRIVED, TransitionActor.MASTER)
        when (result) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> return bookingReadEnrichmentService.assembleDto(booking)
            is TransitionResult.Rejected -> throw BusinessRuleException(result.reason, ErrorCode.BOOKING_INVALID_STATUS_TRANSITION)
        }

        // Time validation: no earlier than 60 min before startsAt
        val earliestArrival = booking.startsAt.minus(60, ChronoUnit.MINUTES)
        if (Instant.now(clock).isBefore(earliestArrival)) {
            throw BusinessRuleException("Нельзя отметить приход раньше чем за 60 минут до записи")
        }

        booking.status = BookingStatus.CLIENT_ARRIVED
        if (booking.arrivedAt == null) booking.arrivedAt = Instant.now(clock)
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        // Trigger capture for TWO_STAGE
        val action = paymentService.resolveArrivalAction(booking)
        paymentService.executePaymentAction(booking.id!!, action)

        // F84: BookingClientArrived has no notification handler today —
        // OutboxProcessingService logs a single "No handlers registered" WARN
        // per event. Kept emitted on purpose: lifecycle audit + downstream
        // consumers (analytics, salon presence dashboards) may want to
        // subscribe later, and the outbox row preserves the chain. To wire
        // a real notification, add the event to BookingEmailSmsNotificationHandler
        // / BookingPushNotificationHandler `supportedTypes()` plus content
        // branches in NotificationContentBuilder.
        outboxService.publish(DomainEvent.BookingClientArrived(booking.id!!, booking.toNotificationData()))
        meterRegistry.counter("bookings.client_arrived").increment()
        auditService.log("CLIENT_ARRIVED", masterUser.id, "BOOKING", bookingId.toString())

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    // --- Admin booking management ---

    /**
     * Cancel a booking in its OWN transaction (REQUIRES_NEW). Used by batch
     * callers (e.g. master block) that loop over many bookings: a failure to
     * cancel one booking rolls back only that booking's transaction, never the
     * caller's surrounding transaction. Without this, a cancel that writes then
     * throws would mark the SHARED transaction rollback-only and poison the
     * caller's commit (UnexpectedRollbackException). Delegates to
     * [adminCancelBooking] — identical signature and behaviour.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun adminCancelBookingInNewTx(bookingId: UUID, reason: String, actor: User): AdminBookingActionResult =
        adminCancelBooking(bookingId, reason, actor)

    @Transactional
    fun adminCancelBooking(bookingId: UUID, reason: String, actor: User): AdminBookingActionResult {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        val oldStatus = booking.status

        val policyResult = bookingLifecyclePolicy.validateTransition(oldStatus, BookingStatus.CANCELLED, TransitionActor.SYSTEM)
        when (policyResult) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> {
                return AdminBookingActionResult(
                    booking = bookingReadEnrichmentService.assembleDto(booking),
                    oldStatus = oldStatus.name,
                    newStatus = oldStatus.name,
                    action = "ADMIN_CANCEL",
                    changed = false,
                    paymentOutcome = null,
                    promoOutcome = null,
                )
            }
            is TransitionResult.Rejected -> throw BusinessRuleException(
                policyResult.reason,
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_CANCEL"),
            )
        }

        val trimmedReason = reason.trim()
        val now = Instant.now(clock)
        booking.status = BookingStatus.CANCELLED
        booking.cancelledBy = CancelledBy.SYSTEM
        booking.cancelReason = trimmedReason
        booking.isLateCancellation = false
        booking.cancelledAt = now
        booking.updatedAt = now
        bookingRepository.save(booking)

        val financialResult = fundingReversalService.reverseAll(booking, CancelledBy.SYSTEM, false)
        val paymentOutcome = financialResult.paymentAction::class.simpleName
        val promoOutcome = financialResult.promoOutcome

        val notificationData = booking.toNotificationData().copy(
            initiatedBy = "ADMIN",
            initiatedByUserId = actor.id,
        )
        outboxService.publish(DomainEvent.BookingCancelled(booking.id!!, notificationData))

        auditService.log(
            "ADMIN_CANCEL_BOOKING", actor.id, "BOOKING", bookingId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "oldStatus" to oldStatus.name,
                    "newStatus" to "CANCELLED",
                    "reason" to trimmedReason,
                    "paymentOutcome" to paymentOutcome,
                    "promoOutcome" to promoOutcome,
                ),
            ),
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
            .orElseThrow { NotFoundException("Запись не найдена") }
        val oldStatus = booking.status

        val policyResult = bookingLifecyclePolicy.validateTransition(oldStatus, BookingStatus.CONFIRMED, TransitionActor.SYSTEM)
        when (policyResult) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> {
                return AdminBookingActionResult(
                    booking = bookingReadEnrichmentService.assembleDto(booking),
                    oldStatus = oldStatus.name,
                    newStatus = oldStatus.name,
                    action = "ADMIN_CONFIRM",
                    changed = false,
                    paymentOutcome = null,
                    promoOutcome = null,
                )
            }
            is TransitionResult.Rejected -> throw BusinessRuleException(
                policyResult.reason,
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
            objectMapper.writeValueAsString(
                mapOf(
                    "oldStatus" to oldStatus.name,
                    "newStatus" to "CONFIRMED",
                    "reason" to trimmedReason,
                ),
            ),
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
            .orElseThrow { NotFoundException("Запись не найдена") }
        val oldStatus = booking.status

        val policyResult = bookingLifecyclePolicy.validateTransition(oldStatus, BookingStatus.COMPLETED, TransitionActor.SYSTEM)
        when (policyResult) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> {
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
            is TransitionResult.Rejected -> throw BusinessRuleException(
                policyResult.reason,
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_COMPLETE",
                    "allowedFrom" to "CONFIRMED,CLIENT_ARRIVED"),
            )
        }

        val trimmedReason = reason.trim()
        booking.status = BookingStatus.COMPLETED
        booking.completedAt = Instant.now(clock)
        booking.updatedAt = Instant.now(clock)
        bookingRepository.save(booking)

        // Verify payment state — warn but don't block
        val payment = paymentQueryService.findByBookingId(booking.id!!)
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
            objectMapper.writeValueAsString(
                mapOf(
                    "oldStatus" to oldStatus.name,
                    "newStatus" to "COMPLETED",
                    "reason" to trimmedReason,
                    "paymentInconsistent" to paymentInconsistent,
                ),
            ),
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
            .orElseThrow { NotFoundException("Запись не найдена") }
        val oldStatus = booking.status

        val policyResult = bookingLifecyclePolicy.validateTransition(oldStatus, BookingStatus.NO_SHOW, TransitionActor.SYSTEM)
        when (policyResult) {
            is TransitionResult.Allowed -> { /* proceed */ }
            is TransitionResult.AlreadyInState -> {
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
            is TransitionResult.Rejected -> throw BusinessRuleException(
                policyResult.reason,
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
                mapOf("currentStatus" to oldStatus.name, "action" to "ADMIN_NO_SHOW", "allowedFrom" to "CONFIRMED"),
            )
        }

        val trimmedReason = reason.trim()
        val now = Instant.now(clock)
        booking.status = BookingStatus.NO_SHOW
        booking.updatedAt = now
        booking.noShowAt = now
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
            objectMapper.writeValueAsString(
                mapOf(
                    "oldStatus" to oldStatus.name,
                    "newStatus" to "NO_SHOW",
                    "reason" to trimmedReason,
                    "paymentOutcome" to paymentOutcome,
                ),
            ),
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
}
