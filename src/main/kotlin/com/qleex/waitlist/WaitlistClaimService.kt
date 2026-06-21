package com.qleex.waitlist

import com.qleex.bookings.BookingService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.lock.SchedulerLockService
import com.qleex.users.entity.User
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Batch 4 #12 Инкр.3 — race-safe one-tap claim of an OFFERED waitlist slot.
 *
 * Before this, the offer notification merely deep-linked to the normal booking page and the client
 * raced everyone else — the OFFERED status held nothing. Now a single call books the offered client
 * into the first available slot for their (service, date, optional window) and lets
 * [BookingService.createBooking] convert the entry to BOOKED (via its existing `markBookedIfMatching`).
 *
 * Two layers of race-safety:
 *  - **Per-entry lock** — concurrent claims for the same entry (double-tap / retry) are serialized
 *    so the client can never be booked into two slots; the second waiter re-reads the entry as BOOKED.
 *  - **gist anti-double-book** — the booking INSERT is the real arbiter against OTHER clients; on a
 *    lost race (typed `conflict=SLOT_TAKEN` marker) we try the next free slot.
 *
 * This service is **intentionally NOT `@Transactional`**: each `createBooking` runs in its own
 * transaction, so a gist rollback on one attempt doesn't poison the retry loop. Because of that the
 * entry is loaded via [WaitlistEntryRepository.findByIdWithDetails] (fetch-join) so its LAZY
 * client/master/service can be read after the session closes.
 */
@Service
class WaitlistClaimService(
    private val repository: WaitlistEntryRepository,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val bookingService: BookingService,
    private val lockService: SchedulerLockService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun claim(user: User, entryId: UUID): BookingDto =
        // The per-entry lock is the anti-double-book guard. If app.scheduler.lock.fail-open=true
        // (default false) AND Redis is down, withLock runs the block unguarded — the gist constraint
        // then still blocks same-slot double-book, but two different freed slots could be claimed.
        lockService.withLock("waitlist:claim:$entryId", Duration.ofSeconds(30)) {
            doClaim(user, entryId)
        } ?: throw BusinessRuleException(
            "Обрабатываем ваш запрос — повторите через секунду",
            details = mapOf("reason" to "CLAIM_IN_PROGRESS"),
        )

    private fun doClaim(user: User, entryId: UUID): BookingDto {
        val entry = repository.findByIdWithDetails(entryId) ?: throw notFound()
        // Only the offered client may claim. Return NotFound (not Forbidden) so we don't confirm
        // another client's entry exists.
        if (entry.client.id != user.id) throw notFound()
        if (entry.status != WaitlistEntryStatus.OFFERED) {
            throw BusinessRuleException(
                "Слот ещё не предложен — дождитесь уведомления",
                details = mapOf("reason" to "NOT_OFFERED"),
            )
        }
        val now = Instant.now(clock)
        val expiresAt = entry.offerExpiresAt
        if (expiresAt == null || !expiresAt.isAfter(now)) {
            meterRegistry.counter("waitlist.claim", "result", "expired").increment()
            throw BusinessRuleException(
                "Предложение истекло — слот ушёл следующему в очереди",
                details = mapOf("reason" to "EXPIRED"),
            )
        }

        val slots = slotAvailabilityService
            .getAvailableSlots(entry.master.id!!, entry.desiredDate, listOf(entry.service.id!!))
            .filter { withinWindow(it.startsAt, entry) }

        for (slot in slots) {
            try {
                val booking = bookingService.createBooking(
                    user,
                    CreateBookingDto(masterId = entry.master.id!!, serviceId = entry.service.id!!, startsAt = slot.startsAt),
                )
                meterRegistry.counter("waitlist.claim", "result", "booked").increment()
                return booking
            } catch (ex: BusinessRuleException) {
                // Lost the race for this slot — try the next free one. Real business errors (lead-time,
                // etc.) that aren't a slot conflict propagate.
                if (isSlotConflict(ex)) {
                    log.debug("Waitlist claim race lost on slot {} for entry {} — trying next", slot.startsAt, entryId)
                    continue
                }
                throw ex
            }
        }

        meterRegistry.counter("waitlist.claim", "result", "slot_taken").increment()
        throw BusinessRuleException(
            "Свободных слотов не осталось — их только что заняли",
            details = mapOf("reason" to "SLOT_TAKEN"),
        )
    }

    /**
     * Did `createBooking` fail because the slot was taken (vs a real business rule)? Prefer the typed
     * `conflict=SLOT_TAKEN` marker (gist race); fall back to the legacy message for the in-memory
     * overlap pre-check that doesn't carry the marker.
     */
    private fun isSlotConflict(ex: BusinessRuleException): Boolean =
        ex.details?.get("conflict") == "SLOT_TAKEN" || ex.message?.contains("занято") == true

    /** Slots are already schedule-constrained by SlotEngine; narrow to the entry's optional window. */
    private fun withinWindow(slotStart: Instant, entry: WaitlistEntry): Boolean {
        val from = entry.desiredTimeFrom ?: return true
        val to = entry.desiredTimeTo ?: return true
        val zone = runCatching { ZoneId.of(entry.master.timezone) }.getOrDefault(ZoneId.of("UTC"))
        val windowStart = entry.desiredDate.atTime(from).atZone(zone).toInstant()
        val windowEnd = entry.desiredDate.atTime(to).atZone(zone).toInstant()
        return slotStart >= windowStart && slotStart < windowEnd
    }

    private fun notFound() = NotFoundException("Заявка в листе ожидания не найдена")
}
