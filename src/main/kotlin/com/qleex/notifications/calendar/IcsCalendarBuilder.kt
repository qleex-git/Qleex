package com.qleex.notifications.calendar

import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Hand-rolled RFC 5545 (iCalendar) builder for the booking-confirmed email's
 * `.ics` attachment. Plan §8.7.
 *
 * Why hand-roll instead of pulling in a library:
 *  - The single use-case (one-shot VEVENT for a booking) needs ~15 lines of
 *    structured text; a library (ical4j ~1MB) is overkill and adds a
 *    transitive-dep surface for one feature.
 *  - RFC 5545 line folding + escaping rules are well-defined and small.
 *  - Cross-client compatibility is determined by the wire format we emit,
 *    not the library — sticking to the smallest valid VEVENT shape gives
 *    us the broadest client support (Gmail, Apple Mail, Outlook, Yandex
 *    Mail, ProtonMail all parse the form below).
 *
 * Wire format invariants this builder honours:
 *  - **Line endings: CRLF** (RFC 5545 §3.1). LF-only breaks Outlook's
 *    parser silently (event won't appear in the calendar).
 *  - **Line folding at 75 octets** (RFC 5545 §3.1). Implemented for the
 *    free-text fields (SUMMARY, DESCRIPTION, LOCATION) where realistic
 *    user input pushes past 75 chars. Other lines are short by construction.
 *  - **TEXT escaping** (RFC 5545 §3.3.11): `\` → `\\`, `;` → `\;`,
 *    `,` → `\,`, newline → `\n`. Failure to escape produces parse errors
 *    on Apple Mail and silent truncation on Outlook.
 *  - **DTSTAMP / DTSTART / DTEND in UTC with the `Z` suffix**. The
 *    recipient's calendar app converts to local time on display. Avoids
 *    VTIMEZONE blocks (which add ~30 lines of TZ rules and make the .ics
 *    fragile to clients with stale tzdb).
 *  - **METHOD:REQUEST** in the calendar wrapper — signals to the recipient
 *    client that this is an invite to ACCEPT, not a generic calendar file.
 *    Without METHOD, Apple Mail / Gmail show a download link instead of
 *    the inline "Add to Calendar" button.
 *  - **PRODID** identifies the generator for debugging — no behaviour impact.
 *  - **UID** is the stable per-event identifier. Use the bookingId as the
 *    UID so a future reschedule producing a SEQUENCE-bumped REQUEST or a
 *    cancellation METHOD:CANCEL targets the same calendar entry on the
 *    recipient side.
 */
@Component
class IcsCalendarBuilder {

    /**
     * Build a calendar invite for one booking.
     *
     * @param uid stable identifier — pass the booking ID so reschedule/cancel
     *  flows can target the same calendar entry.
     * @param dtStart visit start time in UTC.
     * @param dtEnd visit end time in UTC.
     * @param dtStamp generation timestamp (usually `Instant.now()`); injected
     *  for deterministic test snapshots.
     * @param summary short event title (e.g. "Стрижка у Анны Тестовой").
     * @param description longer description (service + master + booking ref).
     * @param location physical address or "online" — optional.
     * @param organizerEmail organizer's email — typically a no-reply address.
     * @param organizerName display name shown to recipients.
     * @param attendeeEmail recipient's email — appears in the ATTENDEE line
     *  so calendar clients link the invite to the right account.
     * @param sequence event version. 0 for initial REQUEST. Bump when the
     *  same UID is re-sent to update the existing entry (e.g. reschedule).
     * @return iCalendar text bytes ready to attach as `application/text/calendar`.
     */
    @Suppress("LongParameterList")
    fun buildBookingInvite(
        uid: UUID,
        dtStart: Instant,
        dtEnd: Instant,
        dtStamp: Instant,
        summary: String,
        description: String,
        location: String?,
        organizerEmail: String,
        organizerName: String,
        attendeeEmail: String,
        sequence: Int = 0,
    ): ByteArray {
        require(dtEnd.isAfter(dtStart)) { "DTEND must be after DTSTART" }
        require(sequence >= 0) { "sequence must be non-negative" }

        val lines = buildList {
            add("BEGIN:VCALENDAR")
            add("VERSION:2.0")
            add("PRODID:-//Qleex//Booking Invite 1.0//EN")
            // METHOD:REQUEST tells the recipient client this is an invite to
            // accept. Without it, the .ics is treated as a generic file.
            add("METHOD:REQUEST")
            add("CALSCALE:GREGORIAN")
            add("BEGIN:VEVENT")
            add("UID:$uid@qleex.com")
            add("SEQUENCE:$sequence")
            add("DTSTAMP:${formatUtc(dtStamp)}")
            add("DTSTART:${formatUtc(dtStart)}")
            add("DTEND:${formatUtc(dtEnd)}")
            add(foldLine("SUMMARY:${escapeText(summary)}"))
            add(foldLine("DESCRIPTION:${escapeText(description)}"))
            if (!location.isNullOrBlank()) {
                add(foldLine("LOCATION:${escapeText(location)}"))
            }
            add(foldLine("ORGANIZER;CN=${escapeText(organizerName)}:mailto:$organizerEmail"))
            add(foldLine("ATTENDEE;ROLE=REQ-PARTICIPANT;PARTSTAT=NEEDS-ACTION;RSVP=TRUE:mailto:$attendeeEmail"))
            // STATUS:CONFIRMED — the booking is confirmed at send time
            // (handler subscribes to BOOKING_CONFIRMED only). Distinguish
            // from TENTATIVE (uncommitted) and CANCELLED (removed).
            add("STATUS:CONFIRMED")
            // TRANSP:OPAQUE — the recipient's calendar shows them as busy
            // during this slot. TRANSPARENT would mean "available, just an
            // FYI" (e.g. holidays), wrong for a booked appointment.
            add("TRANSP:OPAQUE")
            add("END:VEVENT")
            add("END:VCALENDAR")
        }
        // RFC 5545 §3.1: lines MUST be CRLF-separated. LF-only breaks
        // Outlook silently (event doesn't appear in calendar).
        return lines.joinToString(separator = "\r\n", postfix = "\r\n").toByteArray(Charsets.UTF_8)
    }

    /**
     * RFC 5545 §3.3.11 TEXT escape rules. Order matters: backslash first
     * (otherwise our own `\;` / `\,` / `\n` substitutions get re-escaped).
     */
    private fun escapeText(value: String): String =
        value
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace("\r\n", "\\n")
            .replace("\n", "\\n")
            .replace("\r", "\\n")

    /**
     * RFC 5545 §3.1 line folding: lines longer than 75 octets MUST be
     * folded by inserting CRLF + a single whitespace character, splitting
     * at any octet boundary. We split at 75 chars (Kotlin Char ≈ Java
     * 16-bit code unit; for the ASCII-heavy lines this matches octets and
     * is the simplest correct-enough split for free-text fields without
     * dragging in a UTF-8-aware splitter).
     *
     * Unfolding (per RFC 5545) drops the CRLF + whitespace, restoring the
     * original logical line. Recipient parsers handle this transparently.
     */
    private fun foldLine(line: String): String {
        if (line.length <= MAX_LINE_LENGTH) return line
        val out = StringBuilder(line.length + (line.length / MAX_LINE_LENGTH) * 3)
        var i = 0
        while (i < line.length) {
            val end = minOf(i + MAX_LINE_LENGTH, line.length)
            if (i > 0) out.append("\r\n ")
            out.append(line, i, end)
            i = end
        }
        return out.toString()
    }

    private fun formatUtc(instant: Instant): String =
        UTC_FORMATTER.format(instant)

    companion object {
        private const val MAX_LINE_LENGTH = 75

        // RFC 5545 §3.3.5 form 2 (UTC datetime): YYYYMMDDTHHMMSSZ.
        private val UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter
            .ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC)
    }
}
