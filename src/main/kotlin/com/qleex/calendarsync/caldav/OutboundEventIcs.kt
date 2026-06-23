package com.qleex.calendarsync.caldav

import com.qleex.calendarsync.OutboundCalendarEvent
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * T2.2 — serialise an [OutboundCalendarEvent] into a single-event VCALENDAR for a CalDAV PUT. Hand-built
 * (no ical4j), CRLF + RFC-5545 text escaping, UTC DTSTART/DTEND. The event is already PII-resolved by the
 * push service (summary/description are either real or the opaque «Занято» — this builder never decides).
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
        sb.line("DTSTAMP:${UTC_BASIC.format(event.startsAt)}")
        sb.line("DTSTART:${UTC_BASIC.format(event.startsAt)}")
        sb.line("DTEND:${UTC_BASIC.format(event.endsAt)}")
        sb.line("SUMMARY:${escape(event.summary)}")
        event.description?.let { sb.line("DESCRIPTION:${escape(it)}") }
        event.location?.let { sb.line("LOCATION:${escape(it)}") }
        sb.line("TRANSP:OPAQUE")
        sb.line("STATUS:CONFIRMED")
        sb.line("END:VEVENT")
        sb.line("END:VCALENDAR")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun StringBuilder.line(s: String) = append(s).append("\r\n")

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace(";", "\\;")
        .replace(",", "\\,")
        .replace("\r\n", "\\n")
        .replace("\n", "\\n")
}
