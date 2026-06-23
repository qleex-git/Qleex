package com.qleex.calendarsync

import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import com.qleex.calendarsync.repository.CalendarSyncAccountRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

/** Normalised booking facts the push needs, decoupled from the specific outbox event shape. */
data class PushBookingInfo(
    val masterProfileId: UUID,
    val bookingId: UUID,
    val startsAt: Instant,
    val endsAt: Instant,
    val serviceName: String,
    /** Null when the source event didn't carry it (e.g. reschedule) → treated as no client detail. */
    val clientName: String? = null,
)

/**
 * T2.2 — PUSH: mirror a Qleex booking onto the master's connected external calendar(s). The 152-ФЗ gate
 * lives here: for a RU-resident calendar the event carries the service + client name; for a FOREIGN one
 * it is an opaque «Занято» block with NO client detail. Idempotent on a booking-derived UID, so a
 * re-push updates and a cancel deletes the same event. Best-effort + resilient: a single account's push
 * failure is logged + metered, never thrown (a booking must never fail because an external calendar is
 * down). All PII decisions funnel through [CalendarPiiPolicy] — the only place that decides exposure.
 */
@Service
class CalendarPushService(
    private val accountRepository: CalendarSyncAccountRepository,
    private val ports: List<CalendarSyncPort>,
    private val properties: CalendarSyncProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Create-or-update the external event for a confirmed/rescheduled booking on every push-capable account. */
    fun pushBooking(info: PushBookingInfo) {
        if (!properties.enabled) return
        val externalUid = uidFor(info.bookingId)
        forEachPushAccount(info.masterProfileId) { account, port ->
            val allowsPii = CalendarPiiPolicy.allowsClientPii(account.piiLocality)
            val summary = if (allowsPii) {
                listOfNotNull(info.serviceName, info.clientName).joinToString(" — ").ifBlank { info.serviceName }
            } else {
                CalendarPiiPolicy.OPAQUE_BUSY_SUMMARY
            }
            // Never put any client detail in the description for a foreign calendar.
            val description = if (allowsPii) "Qleex" else null
            port.pushEvent(
                account,
                OutboundCalendarEvent(externalUid, info.startsAt, info.endsAt, summary, description),
            )
            meterRegistry.counter("calendarsync.push", "op", "upsert", "pii", allowsPii.toString()).increment()
        }
    }

    /** Remove the external event for a cancelled (or rescheduled-away) booking. */
    fun removeBooking(masterProfileId: UUID, bookingId: UUID) {
        if (!properties.enabled) return
        val externalUid = uidFor(bookingId)
        forEachPushAccount(masterProfileId) { account, port ->
            port.deleteEvent(account, externalUid)
            meterRegistry.counter("calendarsync.push", "op", "delete").increment()
        }
    }

    private inline fun forEachPushAccount(masterProfileId: UUID, action: (com.qleex.calendarsync.entity.CalendarSyncAccount, CalendarSyncPort) -> Unit) {
        val accounts = accountRepository.findAllByMasterId(masterProfileId)
            .filter { it.status == SyncAccountStatus.ACTIVE && it.direction != SyncDirection.PULL }
        for (account in accounts) {
            val port = ports.firstOrNull { it.supports(account.provider) } ?: continue
            try {
                action(account, port)
            } catch (e: Exception) {
                // Best-effort: an external calendar being down must not break the booking flow.
                meterRegistry.counter("calendarsync.push", "op", "error").increment()
                log.warn("Calendar push failed for account {} (master {}): {}", account.id, masterProfileId, e.message)
            }
        }
    }

    /** Stable, booking-derived UID so update + delete target the same external event. */
    private fun uidFor(bookingId: UUID): String = "qleex-booking-$bookingId"
}
