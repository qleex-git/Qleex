package com.qleex.calendarsync

import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.CalendarProvider
import java.time.Instant
import java.time.ZoneId

/**
 * T2.2 — transport abstraction over an external calendar. Implementations (CalDAV over RestClient, an
 * ICS fallback, …) handle the wire protocol; the sync SERVICES handle policy. In particular the port
 * is **PII-agnostic**: it pushes exactly the [OutboundCalendarEvent] it is given. The push service is
 * the single place that consults [CalendarPiiPolicy] and decides whether [OutboundCalendarEvent.summary]
 * / description carry client details or just an opaque «Занято» — the port must never re-add PII.
 */
interface CalendarSyncPort {

    /** True if this port speaks for [provider] (lets a registry dispatch by account.provider). */
    fun supports(provider: CalendarProvider): Boolean

    /**
     * Read external busy intervals for [account] within [from, to). Read-only on the external side.
     * [fallbackZone] = the master's timezone, used to resolve floating / all-day events.
     */
    fun pullBusy(account: CalendarSyncAccount, from: Instant, to: Instant, fallbackZone: ZoneId): List<ExternalBusyInterval>

    /**
     * Create-or-update an event on the external calendar. [event] is already PII-resolved by the
     * caller. Returns the external uid + etag so the booking↔event link can be persisted for later
     * update/delete. Idempotent on [OutboundCalendarEvent.externalUid].
     */
    fun pushEvent(account: CalendarSyncAccount, event: OutboundCalendarEvent): PushResult

    /** Remove a previously-pushed event (e.g. on booking cancellation). No-op if already gone. */
    fun deleteEvent(account: CalendarSyncAccount, externalUid: String)
}

/** A busy interval read from an external calendar — mapped into a master_time_blocks(EXTERNAL_SYNC) row. */
data class ExternalBusyInterval(
    val externalUid: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val etag: String? = null,
)

/**
 * An event to publish to an external calendar. [summary]/[description] are ALREADY redacted-or-not by
 * the push service per [CalendarPiiPolicy]; the port serialises them verbatim. [externalUid] is a
 * stable, Qleex-assigned id (booking-derived) so re-push updates rather than duplicates.
 */
data class OutboundCalendarEvent(
    val externalUid: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val summary: String,
    val description: String? = null,
    val location: String? = null,
)

/** Result of a push: the external uid + (optional) etag for the booking↔event link. */
data class PushResult(
    val externalUid: String,
    val etag: String? = null,
)
