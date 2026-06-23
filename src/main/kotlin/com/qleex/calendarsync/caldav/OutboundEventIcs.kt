package com.qleex.calendarsync.caldav

import com.qleex.calendarsync.OutboundCalendarEvent
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * T2.2 — serialise an [OutboundCalendarEvent] into a single-event VCALENDAR for a CalDAV PUT. Hand-built
 * (no ical4j): CRLF, RFC-5545 text escaping, UTF-8-aware 75-octet line folding, UTC DTSTART/DTEND. The
 * event is already PII-resolved by the push service (summary/description are either real or the opaque
 * «Занято» — this builder never decides).
 */
object OutboundEventIcs {
    private val UTC_BASIC: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun build(event: OutboundCalendarEvent): ByteArray {
        val sb = StringBuilder()
        sb.line("BEGIN:VCALENDAR")
        sb.line("VERSION:2.0")
        sb.line("PRODID:-//Qleex//Calendar Sync//RU")
        sb.line("METHOD:PUBLISH")
        sb.line("BEGIN:VEVENT")
        sb.line("UID:${event.externalUid}")
        // DTSTAMP = when this object was generated (RFC-5545 §3.7.4), used by iCloud for conflict
        // resolution — must be now(), NOT the event start.
        sb.line("DTSTAMP:${UTC_BASIC.format(Instant.now())}")
        sb.line("DTSTART:${UTC_BASIC.format(event.startsAt)}")
        sb.line("DTEND:${UTC_BASIC.format(event.endsAt)}")
        sb.foldedLine("SUMMARY:${escape(event.summary)}")
        event.description?.let { sb.foldedLine("DESCRIPTION:${escape(it)}") }
        event.location?.let { sb.foldedLine("LOCATION:${escape(it)}") }
        sb.line("TRANSP:OPAQUE")
        sb.line("STATUS:CONFIRMED")
        sb.line("END:VEVENT")
        sb.line("END:VCALENDAR")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun StringBuilder.line(s: String) = append(s).append("\r\n")

    /** RFC-5545 §3.1 content-line folding: ≤75 octets/line, continuation lines start with a space.
     *  Folds on CHARACTER boundaries so a multibyte UTF-8 char is never split. */
    private fun StringBuilder.foldedLine(s: String) {
        var bytesOnLine = 0
        for (ch in s) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (bytesOnLine + chBytes > 75) {
                append("\r\n ") // fold: CRLF + leading space (the space counts as 1 octet on the new line)
                bytesOnLine = 1
            }
            append(ch)
            bytesOnLine += chBytes
        }
        append("\r\n")
    }

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace(";", "\\;")
        .replace(",", "\\,")
        .replace("\r\n", "\\n")
        .replace("\r", "\\n") // a lone CR must not survive into the line (some parsers split on it)
        .replace("\n", "\\n")
}
