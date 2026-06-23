package com.qleex.calendarsync.caldav

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

class CalDavResponseParserTest {

    private val moscow = ZoneId.of("Europe/Moscow")

    private fun multistatus(vararg events: Pair<String, String>): String {
        val responses = events.joinToString("\n") { (etag, ics) ->
            """
            <d:response>
              <d:href>/cal/${etag}.ics</d:href>
              <d:propstat><d:prop>
                <d:getetag>"$etag"</d:getetag>
                <c:calendar-data>$ics</c:calendar-data>
              </d:prop></d:propstat>
            </d:response>
            """.trimIndent()
        }
        return """<?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
            $responses
            </d:multistatus>""".trimIndent()
    }

    private fun vevent(uid: String, body: String) =
        "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:$uid\n$body\nEND:VEVENT\nEND:VCALENDAR"

    @Test
    fun `parses a UTC event with explicit DTEND`() {
        val xml = multistatus("e1" to vevent("u1", "DTSTART:20260115T100000Z\nDTEND:20260115T113000Z"))
        val result = CalDavResponseParser.parseBusyIntervals(xml, moscow)

        assertEquals(1, result.size)
        assertEquals("u1", result[0].externalUid)
        assertEquals(Instant.parse("2026-01-15T10:00:00Z"), result[0].startsAt)
        assertEquals(Instant.parse("2026-01-15T11:30:00Z"), result[0].endsAt)
        assertEquals("e1", result[0].etag)
    }

    @Test
    fun `resolves a TZID local time to the right instant`() {
        // 13:00 Europe/Moscow (UTC+3) = 10:00Z
        val xml = multistatus("e2" to vevent("u2", "DTSTART;TZID=Europe/Moscow:20260115T130000\nDTEND;TZID=Europe/Moscow:20260115T140000"))
        val result = CalDavResponseParser.parseBusyIntervals(xml, moscow)

        assertEquals(Instant.parse("2026-01-15T10:00:00Z"), result[0].startsAt)
        assertEquals(Instant.parse("2026-01-15T11:00:00Z"), result[0].endsAt)
    }

    @Test
    fun `all-day VALUE=DATE event spans one day in the fallback zone`() {
        val xml = multistatus("e3" to vevent("u3", "DTSTART;VALUE=DATE:20260115"))
        val result = CalDavResponseParser.parseBusyIntervals(xml, moscow)

        // 2026-01-15 00:00 MSK = 2026-01-14T21:00Z; +1 day with no DTEND.
        assertEquals(Instant.parse("2026-01-14T21:00:00Z"), result[0].startsAt)
        assertEquals(Instant.parse("2026-01-15T21:00:00Z"), result[0].endsAt)
    }

    @Test
    fun `uses DURATION when DTEND is absent`() {
        val xml = multistatus("e4" to vevent("u4", "DTSTART:20260115T100000Z\nDURATION:PT90M"))
        val result = CalDavResponseParser.parseBusyIntervals(xml, moscow)

        assertEquals(Instant.parse("2026-01-15T11:30:00Z"), result[0].endsAt)
    }

    @Test
    fun `parses multi-day DURATION (PnDTnH)`() {
        val xml = multistatus("e5" to vevent("u5", "DTSTART:20260115T100000Z\nDURATION:P2DT1H"))
        val result = CalDavResponseParser.parseBusyIntervals(xml, moscow)

        assertEquals(Instant.parse("2026-01-17T11:00:00Z"), result[0].endsAt)
    }

    @Test
    fun `unfolds RFC-5545 folded lines`() {
        // A UID split across a folded continuation line (leading space).
        val ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:very-long-\n uid-123\nDTSTART:20260115T100000Z\nDTEND:20260115T110000Z\nEND:VEVENT\nEND:VCALENDAR"
        val result = CalDavResponseParser.parseBusyIntervals(multistatus("e6" to ics), moscow)
        assertEquals("very-long-uid-123", result[0].externalUid)
    }

    @Test
    fun `skips an event with no UID rather than failing the batch`() {
        val good = vevent("ok", "DTSTART:20260115T100000Z\nDTEND:20260115T110000Z")
        val bad = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:20260115T100000Z\nEND:VEVENT\nEND:VCALENDAR" // no UID
        val result = CalDavResponseParser.parseBusyIntervals(multistatus("bad" to bad, "good" to good), moscow)
        assertEquals(1, result.size)
        assertEquals("ok", result[0].externalUid)
    }

    @Test
    fun `malformed XML yields an empty list (never throws)`() {
        assertTrue(CalDavResponseParser.parseBusyIntervals("<not-valid", moscow).isEmpty())
    }

    @Test
    fun `is XXE-safe — a DOCTYPE with an external entity does not expand and is rejected`() {
        val xxe = """<?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>&xxe;</d:href></d:response></d:multistatus>"""
        // disallow-doctype-decl=true → the parse fails → empty (no entity expansion, no file read).
        assertTrue(CalDavResponseParser.parseBusyIntervals(xxe, moscow).isEmpty())
    }
}
