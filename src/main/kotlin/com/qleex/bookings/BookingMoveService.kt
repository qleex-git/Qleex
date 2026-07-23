package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.MoveBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.BookingMovedEventData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.users.entity.User
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * MASTER in-place booking "move" (drag-to-reschedule).
 *
 * **Owns**: same-row time mutation under a pessimistic lock + overlap revalidation +
 * event/audit emission. Distinct from [RescheduleCommandService] (client cancel+recreate
 * with payment reconciliation + MAX_RESCHEDULES). A move:
 * - does NOT touch `rescheduleCount` / MAX_RESCHEDULES,
 * - does NOT run client lead-time validation (`assertBookable` only checks the schedule
 *   window + overlap, not min-advance — a master may move freely),
 * - is idempotent on `moveId` (deferred-undo flush + retry safe; recorded only on commit),
 * - supports `validateOnly` dry-run (no lock, no mutation) for the live overlap-ghost.
 */
@Service
class BookingMoveService(
    private val bookingRepository: BookingRepository,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val objectMapper: ObjectMapper,
    private val moveIdempotencyGuard: MoveIdempotencyGuard,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private val MOVABLE_STATUSES = setOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)
    }

    @Transactional
    fun moveBooking(user: User, bookingId: UUID, dto: MoveBookingDto): BookingDto {
        // Dry-run (live overlap-ghost, polled on every drag tick): no pessimistic lock and no
        // mutation — a non-locking read is enough to validate schedule-window + overlap.
        if (dto.validateOnly) return validateMove(user, bookingId, dto)

        // JOIN-FETCH variant: the event payload + audit need client.id, master.user.*,
        // master.displayName/timezone, service.name — all LAZY by default; fetch them before
        // holding the write lock to avoid N+1 SELECTs under the lock.
        val booking = bookingRepository.findByIdForUpdateWithEnrichment(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        requireOwnedAndMovable(user, booking)

        val durationSeconds = resolveDurationSeconds(booking, dto)
        val newStartsAt = dto.startsAt
        val newEndsAt = newStartsAt.plusSeconds(durationSeconds)

        // Idempotent echo paths — short-circuit BEFORE re-validating. A replay of an
        // already-committed move (stale-target case) OR a same-target retry must return 200
        // even if the master's schedule changed since the original move (which would otherwise
        // make assertBookable throw a spurious 409 on a transparent replay).
        if (moveIdempotencyGuard.isCommitted(dto.moveId) ||
            (booking.startsAt == newStartsAt && booking.endsAt == newEndsAt)
        ) {
            return bookingReadEnrichmentService.assembleDto(booking)
        }

        // Genuinely new move → validate the target slot (schedule window + overlap, self-excluded).
        // salonMaster: a salon booking occupies the SALON MASTER's calendar — validate the
        // move against that calendar, the one the salon slot listing is computed from.
        slotAvailabilityService.assertBookable(
            booking.master, newStartsAt, newEndsAt,
            excludeBookingId = booking.id, salonMaster = booking.salonMaster,
        )

        val oldStartsAt = booking.startsAt
        val oldEndsAt = booking.endsAt
        booking.startsAt = newStartsAt
        booking.endsAt = newEndsAt
        booking.updatedAt = Instant.now(clock)
        // The new time invalidates any reminder already dispatched for the OLD slot. The
        // reminder schedulers select on partial indexes (`*_sent_at IS NULL`), so without
        // nulling these the moved booking would never get a reminder for its new time.
        booking.reminder24hSentAt = null
        booking.arrivedReminderSentAt = null
        booking.completeReminderSentAt = null
        try {
            // The gist EXCLUDE constraint re-evaluates on UPDATE; saveAndFlush surfaces a
            // genuine clash with ANOTHER booking here (the FE overlap-ghost is UX-only;
            // this is the authority).
            bookingRepository.saveAndFlush(booking)
        } catch (ex: DataIntegrityViolationException) {
            if (BookingConstraintHelper.isResourceOverlapViolation(ex)) {
                throw BusinessRuleException("Ресурс занят в это время")
            }
            if (BookingConstraintHelper.isOverlapViolation(ex)) {
                throw BusinessRuleException("Это время уже занято. Попробуйте другой слот")
            }
            throw ex
        }

        // Record the moveId ONLY after the OUTER transaction actually commits — a rollback
        // anywhere downstream (e.g. an outbox/audit write failing after this flush) must not
        // poison the key and swallow the legitimate retry. afterCommit fires only on a real
        // commit; the synchronous fallback covers non-transactional contexts (unit tests).
        recordMoveOnCommit(dto.moveId)
        meterRegistry.counter("bookings.moved").increment()

        val bookingIdValue = requireNotNull(booking.id) { "persisted booking has no id" }
        // notifyClient rides on the event; the time is already updated so reminders use the
        // new time regardless. A dedicated BOOKING_MOVED notify handler (Telegram/push/inbox,
        // then email with its own i18n keys) is a fast-follow.
        outboxService.publish(
            DomainEvent.BookingMoved(
                aggregateId = bookingIdValue,
                data = BookingMovedEventData(
                    bookingId = bookingIdValue,
                    oldStartsAt = oldStartsAt,
                    oldEndsAt = oldEndsAt,
                    newStartsAt = newStartsAt,
                    newEndsAt = newEndsAt,
                    notifyClient = dto.notifyClient,
                    clientId = requireNotNull(booking.client.id) { "booking $bookingIdValue has unpersisted client" },
                    masterId = requireNotNull(booking.master.user.id) { "booking $bookingIdValue has unpersisted master user" },
                    masterDisplayName = booking.master.displayName,
                    serviceName = booking.service.name,
                    masterTimezone = booking.master.timezone,
                    masterChatId = booking.master.user.telegramMasterChatId,
                    clientChatId = booking.client.telegramClientChatId,
                    bookingNumber = BookingNumberFormatter.format(booking.bookingNumber),
                ),
            ),
        )

        auditService.log(
            "BOOKING_MOVED", user.id, "BOOKING", bookingIdValue.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "moveId" to dto.moveId,
                    "oldStartsAt" to oldStartsAt,
                    "oldEndsAt" to oldEndsAt,
                    "newStartsAt" to newStartsAt,
                    "newEndsAt" to newEndsAt,
                    "notifyClient" to dto.notifyClient,
                ),
            ),
        )

        return bookingReadEnrichmentService.assembleDto(booking)
    }

    /** Non-locking dry-run: validate ownership/status/schedule/overlap, mutate nothing. */
    private fun validateMove(user: User, bookingId: UUID, dto: MoveBookingDto): BookingDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        requireOwnedAndMovable(user, booking)
        val newEndsAt = dto.startsAt.plusSeconds(resolveDurationSeconds(booking, dto))
        slotAvailabilityService.assertBookable(
            booking.master, dto.startsAt, newEndsAt,
            excludeBookingId = booking.id, salonMaster = booking.salonMaster,
        )
        return bookingReadEnrichmentService.assembleDto(booking)
    }

    private fun requireOwnedAndMovable(user: User, booking: Booking) {
        // 404 (not 403) to avoid leaking the booking's existence to a non-owner.
        if (booking.master.user.id != user.id) throw NotFoundException("Запись не найдена")
        if (booking.status !in MOVABLE_STATUSES) {
            throw BusinessRuleException("Перенос доступен только для активных записей")
        }
    }

    /**
     * Duration applied across the move.
     * - T0.7 resize: when [MoveBookingDto.durationMinutes] is set (drag the block's bottom edge),
     *   that is the new length, letting the master shorten/extend a block in the grid.
     * - plain move: null → preserve the booking's CURRENT visible length (endsAt − startsAt), read
     *   before the mutation (already loaded by the enrichment fetch, so no extra serviceItems SELECT —
     *   and the semantically correct length to keep: a drag-move preserves the block the master sees,
     *   not a re-sum of possibly-since-edited service items).
     */
    private fun resolveDurationSeconds(booking: Booking, dto: MoveBookingDto): Long =
        (dto.durationMinutes?.let { it.toLong() * 60 }
            ?: Duration.between(booking.startsAt, booking.endsAt).seconds)
            // Invariant: a move/resize must keep a positive length. The resize path is @Min(5)-validated;
            // this guards the plain-move path against a corrupt zero-length row sliding past assertBookable
            // (startsAt == endsAt makes every overlap predicate trivially false → silent double-book).
            .also { require(it > 0) { "Длительность записи должна быть положительной" } }

    /**
     * Record the committed moveId for idempotency — ONLY after the outer transaction actually
     * commits, so a downstream rollback (outbox/audit failure after the booking flush) cannot
     * leave a phantom "committed" entry that swallows the legitimate retry. Falls back to a
     * synchronous record when no transaction synchronization is active (e.g. unit tests).
     */
    private fun recordMoveOnCommit(moveId: UUID) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() {
                    moveIdempotencyGuard.markCommitted(moveId)
                }
            })
        } else {
            moveIdempotencyGuard.markCommitted(moveId)
        }
    }
}
