package com.qleex.calendarsync.caldav

import com.qleex.calendarsync.OutboundCalendarEvent
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class OutboundEventIcsTest {

    @Test
    fun `builds a single-event VCALENDAR with UTC times and the given UID`() {
        val ics = String(
            OutboundEventIcs.build(
                OutboundCalendarEvent(
                    externalUid = "qleex-booking-123",
                    startsAt = Instant.parse("2026-01-15T10:00:00Z"),
                    endsAt = Instant.parse("2026-01-15T11:00:00Z"),
                    summary = "Маникюр",
                ),
            ),
        )
        assertTrue(ics.startsWith("BEGIN:VCALENDAR"))
        assertTrue(ics.contains("BEGIN:VEVENT"))
        assertTrue(ics.contains("UID:qleex-booking-123"))
        assertTrue(ics.contains("DTSTART:20260115T100000Z"))
        assertTrue(ics.contains("DTEND:20260115T110000Z"))
        assertTrue(ics.contains("SUMMARY:Маникюр"))
        assertTrue(ics.contains("END:VEVENT"))
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"))
        assertTrue(ics.contains("\r\n"), "must use CRLF line endings")
    }

    @Test
    fun `escapes RFC-5545 special chars in summary`() {
        val ics = String(
            OutboundEventIcs.build(
                OutboundCalendarEvent(
                    externalUid = "u", startsAt = Instant.parse("2026-01-15T10:00:00Z"),
                    endsAt = Instant.parse("2026-01-15T11:00:00Z"),
                    summary = "Стрижка; окрашивание, маникюр",
                ),
            ),
        )
        assertTrue(ics.contains("SUMMARY:Стрижка\\; окрашивание\\, маникюр"))
    }

    @Test
    fun `omits DESCRIPTION when none given (opaque foreign-calendar event)`() {
        val ics = String(
            OutboundEventIcs.build(
                OutboundCalendarEvent(
                    externalUid = "u", startsAt = Instant.parse("2026-01-15T10:00:00Z"),
                    endsAt = Instant.parse("2026-01-15T11:00:00Z"),
                    summary = "Занято", description = null,
                ),
            ),
        )
        assertFalse(ics.contains("DESCRIPTION:"))
    }
}
