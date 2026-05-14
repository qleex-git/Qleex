package com.qleex.notifications.calendar

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * PR-19 — pins the iCalendar (.ics) wire format for booking-confirmed
 * email attachments per plan §8.7.
 *
 * The contract these tests enforce is the cross-client compatibility
 * surface: every assertion below maps to a real client behaviour
 * (Outlook silent-drop on LF-only, Gmail "Open file" vs "Add to Calendar"
 * on missing METHOD, Apple Mail parse errors on unescaped TEXT). A
 * regression to any of them silently degrades the calendar UX for the
 * relevant client cohort.
 */
class IcsCalendarBuilderTest {

    private val builder = IcsCalendarBuilder()
    private val fixedUid = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val fixedDtStart = Instant.parse("2026-06-01T14:00:00Z")
    private val fixedDtEnd = Instant.parse("2026-06-01T15:30:00Z")
    private val fixedDtStamp = Instant.parse("2026-05-15T10:00:00Z")

    private fun build(
        uid: UUID = fixedUid,
        dtStart: Instant = fixedDtStart,
        dtEnd: Instant = fixedDtEnd,
        dtStamp: Instant = fixedDtStamp,
        summary: String = "Стрижка у Анны",
        description: String = "Запись подтверждена.\nЗапись: B-1234",
        location: String? = null,
        organizerEmail: String = "noreply@qleex.com",
        organizerName: String = "Qleex",
        attendeeEmail: String? = "client@example.com",
        sequence: Int = 0,
    ): String = String(
        builder.buildBookingInvite(
            uid = uid,
            dtStart = dtStart,
            dtEnd = dtEnd,
            dtStamp = dtStamp,
            summary = summary,
            description = description,
            location = location,
            organizerEmail = organizerEmail,
            organizerName = organizerName,
            attendeeEmail = attendeeEmail,
            sequence = sequence,
        ),
        Charsets.UTF_8,
    )

    @Test
    fun `every line ends with CRLF (RFC 5545 §3-1) — Outlook silently drops LF-only ics`() {
        val ics = build()
        // Every line break is CRLF. If a regression switched to "\n", split
        // counts diverge.
        val crlfCount = ics.split("\r\n").size - 1
        val bareLfCount = ics.replace("\r\n", "").count { it == '\n' }
        assertTrue(crlfCount > 0, "Output has no CRLF — Outlook will silently drop the event")
        assertEquals(0, bareLfCount, "Output has bare LF that is NOT part of a CRLF — RFC 5545 violation")
    }

    @Test
    fun `METHOD-REQUEST and STATUS-CONFIRMED both present — clients show the inline 'Add to Calendar' CTA`() {
        // Without METHOD:REQUEST, Gmail and Apple Mail render the .ics as a
        // generic file download instead of the inline "Add to Calendar"
        // button. STATUS:CONFIRMED distinguishes from TENTATIVE.
        val ics = build()
        assertTrue(ics.contains("METHOD:REQUEST"))
        assertTrue(ics.contains("STATUS:CONFIRMED"))
    }

    @Test
    fun `UID is stable on the booking ID — reschedule SEQUENCE bump targets the same calendar entry`() {
        // RFC 5545: an incoming REQUEST with an existing UID + higher
        // SEQUENCE replaces the prior entry. Pinning the UID-from-bookingId
        // shape lets a future reschedule flow update the calendar entry
        // in-place rather than creating a duplicate.
        val ics = build()
        assertTrue(ics.contains("UID:11111111-2222-3333-4444-555555555555@qleex.com"))
        assertTrue(ics.contains("SEQUENCE:0"))
    }

    @Test
    fun `DTSTART, DTEND, DTSTAMP all formatted as UTC with Z suffix (RFC 5545 §3-3-5 form 2)`() {
        // Avoids VTIMEZONE blocks (~30 lines of TZ rules + brittle to
        // recipient-side stale tzdb). The recipient's calendar app converts
        // the UTC instant to local time on display.
        val ics = build()
        assertTrue(ics.contains("DTSTART:20260601T140000Z"))
        assertTrue(ics.contains("DTEND:20260601T153000Z"))
        assertTrue(ics.contains("DTSTAMP:20260515T100000Z"))
    }

    @Test
    fun `TEXT escape — semicolons, commas, backslashes, newlines all escaped (RFC 5545 §3-3-11)`() {
        // Apple Mail rejects unescaped semicolons in TEXT fields with a
        // parse error; Outlook silently truncates at the first unescaped
        // comma. The escape order matters: backslash must be first so our
        // own substitutions don't get re-escaped.
        //
        // Positive assertion: the fully-escaped form is in the body. That
        // proves the round-trip — every special character has its escape
        // sequence emitted. (Note: a substring check that "; bang" is
        // absent would falsely fail because "\; bang" contains the
        // unescaped substring; the escape adds a backslash but doesn't
        // remove the underlying char.)
        val ics = build(summary = """Cut; bang, "quote", \backslash and
newline""")
        assertTrue(
            ics.contains("Cut\\; bang\\, \"quote\"\\, \\\\backslash and\\nnewline"),
            "Fully-escaped SUMMARY form not found in body",
        )
        // Verify the literal newline char does NOT appear inside the
        // SUMMARY value — that would break RFC 5545 line structure
        // (SUMMARY value spans exactly one logical line, possibly folded).
        val summaryLineLogical = ics.substringAfter("SUMMARY:").substringBefore("\r\n")
        assertFalse(summaryLineLogical.contains('\n'), "Bare LF in SUMMARY value — value would span multiple lines")
        assertFalse(summaryLineLogical.contains('\r'), "Bare CR in SUMMARY value — value would span multiple lines")
    }

    @Test
    fun `TEXT escape — Cyrillic name with semicolons and commas correctly escaped`() {
        // PR-19 review-fix MED-3: real-world fixture matching production
        // master display names (Cyrillic + RFC 5545 TEXT special chars).
        // The escape logic operates on String chars, so Cyrillic itself
        // doesn't affect escaping — but a mixed fixture pins both
        // correctness AND surfaces UTF-8 byte-folding interaction
        // (HIGH-1) when the escaped value crosses 75 octets.
        val ics = build(summary = "Стрижка; укладка, мастер\\путь")
        val unfolded = ics.replace("\r\n ", "")
        assertTrue(
            unfolded.contains("Стрижка\\; укладка\\, мастер\\\\путь"),
            "Cyrillic-plus-special-chars TEXT escape did not round-trip",
        )
    }

    @Test
    fun `Cyrillic SUMMARY exceeding 75 octets is folded at UTF-8 byte boundaries (RFC 5545 §3-1, PR-19 HIGH-1)`() {
        // PR-19 review-fix HIGH-1: the original char-boundary fold left
        // long Cyrillic SUMMARY values un-folded because String.length
        // counts chars (1 per Cyrillic letter) not bytes (2 per Cyrillic
        // letter in UTF-8). A 50-char Cyrillic SUMMARY = 100 UTF-8 bytes
        // — past 75, must fold. Pin the byte-aware fold here so a
        // regression to char-based folding fails.
        val cyrillicSummary = "Кератиновое выпрямление волос — Александра Петровна Иванова"
        val ics = build(summary = cyrillicSummary)
        // Verify each physical line stays under 76 octets (75 + the
        // single leading-space continuation char on folded lines).
        ics.split("\r\n").forEach { physicalLine ->
            val octets = physicalLine.toByteArray(Charsets.UTF_8).size
            assertTrue(
                octets <= 76,
                "Physical line is $octets octets (max 76 with continuation space): '$physicalLine'",
            )
        }
        // Round-trip: unfolded value must reconstitute to the original.
        val unfolded = ics.replace("\r\n ", "")
        assertTrue(unfolded.contains(cyrillicSummary), "Unfolded SUMMARY does not contain the original Cyrillic value")
    }

    @Test
    fun `attendeeEmail null — ATTENDEE line entirely omitted (PR-19 review-fix HIGH-2)`() {
        // PR-19 review-fix HIGH-2: when the recipient address isn't
        // available (test fixtures, legacy callers), skip ATTENDEE
        // entirely rather than emit a sentinel that breaks the inline
        // RSVP CTA on every client. Pin that omission is what happens
        // and that the rest of the body (METHOD:REQUEST, STATUS:CONFIRMED)
        // still render — clients can still show "Add to Calendar" CTA on
        // METHOD:REQUEST events without ATTENDEE.
        val ics = build(attendeeEmail = null)
        org.junit.jupiter.api.Assertions.assertFalse(
            ics.contains("ATTENDEE"),
            "ATTENDEE line must be omitted when attendeeEmail is null",
        )
        // The rest of the invite contract is still intact.
        assertTrue(ics.contains("METHOD:REQUEST"))
        assertTrue(ics.contains("STATUS:CONFIRMED"))
    }

    @Test
    fun `lines longer than 75 octets are folded with CRLF + space (RFC 5545 §3-1)`() {
        // Crucial for very long SUMMARY / DESCRIPTION fields. Recipient
        // parsers undo the fold by removing the CRLF + leading space.
        val longSummary = "X".repeat(200) // > 75 chars after "SUMMARY:" prefix
        val ics = build(summary = longSummary)
        // The folded representation contains a CRLF followed by a single
        // space character. Look for at least one fold marker on a SUMMARY
        // continuation. We can't assert exact column position trivially
        // due to the "SUMMARY:" prefix, but the presence of "\r\n " (CRLF
        // + space) AND the original 200 X's all surviving is the contract.
        assertTrue(ics.contains("\r\n "), "No fold marker found — long SUMMARY not folded")
        // After unfolding (remove all \r\n + space sequences), the original
        // 200 X's must reconstitute.
        val unfolded = ics.replace("\r\n ", "")
        assertTrue(unfolded.contains("X".repeat(200)))
    }

    @Test
    fun `LOCATION line included only when location is non-blank`() {
        val withLocation = build(location = "Москва, ул. Тверская, 1")
        assertTrue(withLocation.contains("LOCATION:"))

        val withoutLocation = build(location = null)
        assertFalse(withoutLocation.contains("LOCATION:"))

        val withBlankLocation = build(location = "   ")
        assertFalse(withBlankLocation.contains("LOCATION:"))
    }

    @Test
    fun `ORGANIZER includes CN parameter and mailto URI`() {
        val ics = build(organizerEmail = "noreply@qleex.com", organizerName = "Qleex")
        assertTrue(ics.contains("ORGANIZER;CN=Qleex:mailto:noreply@qleex.com"))
    }

    @Test
    fun `ATTENDEE marked NEEDS-ACTION with RSVP=TRUE — recipient client shows accept-decline UI`() {
        val ics = build()
        // The full ATTENDEE line is > 75 chars and gets folded with CRLF + space
        // by the line-folding pass. Unfold first, then assert.
        val unfolded = ics.replace("\r\n ", "")
        assertTrue(
            unfolded.contains("ATTENDEE;ROLE=REQ-PARTICIPANT;PARTSTAT=NEEDS-ACTION;RSVP=TRUE:mailto:client@example.com"),
            "ATTENDEE line not present in (unfolded) body — RSVP UI won't appear in recipient client",
        )
    }

    @Test
    fun `TRANSP-OPAQUE — recipient calendar marks the slot as busy (not free-FYI)`() {
        // OPAQUE = busy, TRANSPARENT = free-FYI. A booked appointment must
        // be OPAQUE so the recipient's calendar shows the slot as
        // unavailable for other invitees.
        val ics = build()
        assertTrue(ics.contains("TRANSP:OPAQUE"))
    }

    @Test
    fun `DTEND must be after DTSTART — guard against reversed timestamps`() {
        assertThrows(IllegalArgumentException::class.java) {
            builder.buildBookingInvite(
                uid = fixedUid,
                dtStart = fixedDtStart,
                dtEnd = fixedDtStart.minusSeconds(60),
                dtStamp = fixedDtStamp,
                summary = "x",
                description = "x",
                location = null,
                organizerEmail = "noreply@qleex.com",
                organizerName = "Qleex",
                attendeeEmail = "x@example.com",
            )
        }
    }

    @Test
    fun `negative sequence rejected — guard against integer underflow in caller`() {
        assertThrows(IllegalArgumentException::class.java) {
            builder.buildBookingInvite(
                uid = fixedUid,
                dtStart = fixedDtStart,
                dtEnd = fixedDtEnd,
                dtStamp = fixedDtStamp,
                summary = "x",
                description = "x",
                location = null,
                organizerEmail = "noreply@qleex.com",
                organizerName = "Qleex",
                attendeeEmail = "x@example.com",
                sequence = -1,
            )
        }
    }

    @Test
    fun `BEGIN-VCALENDAR and END-VCALENDAR wrap the entire body — clients reject malformed envelopes`() {
        val ics = build()
        assertTrue(ics.startsWith("BEGIN:VCALENDAR"))
        assertTrue(ics.trimEnd().endsWith("END:VCALENDAR"))
        assertTrue(ics.contains("BEGIN:VEVENT"))
        assertTrue(ics.contains("END:VEVENT"))
    }
}
