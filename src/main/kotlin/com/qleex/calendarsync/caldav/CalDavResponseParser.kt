package com.qleex.calendarsync.caldav

import com.qleex.calendarsync.ExternalBusyInterval
import org.slf4j.LoggerFactory
import org.xml.sax.InputSource
import java.io.StringReader
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

/**
 * T2.2 — pure parser for a CalDAV `REPORT` (calendar-query) 207-multistatus response: pulls each
 * VEVENT's UID + time range into an [ExternalBusyInterval]. No network, no Spring → fully unit-testable.
 *
 * Hand-rolled (the repo has no ical4j/biweekly; the ICS *generators* are hand-built too). It is
 * deliberately defensive: a single unparseable event is skipped (logged), never fails the whole pull.
 * XML is parsed with a hardened DocumentBuilder (DTD + external entities disabled → no XXE from a
 * misbehaving/hostile CalDAV server).
 */
object CalDavResponseParser {
    private val log = LoggerFactory.getLogger(javaClass)

    private val BASIC_DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private val BASIC_DATE = DateTimeFormatter.ofPattern("yyyyMMdd")

    /**
     * @param fallbackZone the master's timezone — used for floating (no-Z/no-TZID) and all-day events.
     */
    fun parseBusyIntervals(multistatusXml: String, fallbackZone: ZoneId): List<ExternalBusyInterval> {
        val doc = try {
            hardenedBuilder().parse(InputSource(StringReader(multistatusXml)))
        } catch (e: Exception) {
            log.warn("CalDAV multistatus XML did not parse — treating as empty pull: {}", e.message)
            return emptyList()
        }

        val results = mutableListOf<ExternalBusyInterval>()
        val responses = doc.getElementsByTagNameNS("*", "response")
        for (i in 0 until responses.length) {
            val response = responses.item(i)
            val etag = textOfChild(response, "getetag")?.trim('"', ' ')
            val calendarData = textOfChild(response, "calendar-data") ?: continue
            runCatching { parseVevent(calendarData, fallbackZone, etag) }
                .onSuccess { it?.let(results::add) }
                .onFailure { log.debug("Skipping unparseable VEVENT: {}", it.message) }
        }
        return results
    }

    /** Parse one VEVENT's UID + start/end out of a calendar-data ICS body. Returns null if incomplete. */
    private fun parseVevent(ics: String, fallbackZone: ZoneId, etag: String?): ExternalBusyInterval? {
        val lines = unfold(ics)
        // Only the first VEVENT inside the data block is considered (CalDAV returns one event per href).
        var uid: String? = null
        var dtStartLine: String? = null
        var dtEndLine: String? = null
        var durationLine: String? = null
        var inEvent = false
        for (line in lines) {
            when {
                line == "BEGIN:VEVENT" -> inEvent = true
                line == "END:VEVENT" -> break
                !inEvent -> {}
                line.startsWith("UID:") -> uid = line.substringAfter(':').trim()
                line.startsWith("DTSTART") -> dtStartLine = line
                line.startsWith("DTEND") -> dtEndLine = line
                line.startsWith("DURATION:") -> durationLine = line.substringAfter(':').trim()
            }
        }
        if (uid.isNullOrBlank() || dtStartLine == null) return null

        val (start, startWasDate) = parseDateTimeProperty(dtStartLine, fallbackZone)
        val end = when {
            dtEndLine != null -> parseDateTimeProperty(dtEndLine, fallbackZone).first
            durationLine != null -> start.plus(parseIcsDuration(durationLine))
            startWasDate -> start.plus(Duration.ofDays(1)) // all-day with no DTEND → 1 day
            else -> start.plus(Duration.ofHours(1)) // timed with no DTEND/DURATION → RFC5545: 0 length; use 1h busy
        }
        if (!end.isAfter(start)) return null
        return ExternalBusyInterval(externalUid = uid, startsAt = start, endsAt = end, etag = etag)
    }

    /** @return the instant + whether the value was an all-day DATE (affects the default end). */
    private fun parseDateTimeProperty(propLine: String, fallbackZone: ZoneId): Pair<java.time.Instant, Boolean> {
        val value = propLine.substringAfter(':').trim()
        val params = propLine.substringBefore(':').substringAfter(';', "")
        val isDate = params.contains("VALUE=DATE", ignoreCase = true) || (value.length == 8 && !value.contains('T'))

        if (isDate) {
            val date = LocalDate.parse(value, BASIC_DATE)
            return date.atStartOfDay(fallbackZone).toInstant() to true
        }
        if (value.endsWith("Z")) {
            val ldt = LocalDateTime.parse(value.removeSuffix("Z"), BASIC_DATE_TIME)
            return ldt.toInstant(ZoneOffset.UTC) to false
        }
        val tzid = params.split(';').firstOrNull { it.startsWith("TZID=", ignoreCase = true) }?.substringAfter('=')
        val zone = tzid?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: fallbackZone
        val ldt = LocalDateTime.parse(value, BASIC_DATE_TIME)
        return ldt.atZone(zone).toInstant() to false
    }

    /** ISO-8601 duration as used by ICS (PnDTnHnMnS / PnW). java.time.Duration can't do weeks/days→Period split. */
    private fun parseIcsDuration(text: String): Duration {
        val sign = if (text.startsWith("-")) -1 else 1
        val body = text.trimStart('+', '-')
        if (body.startsWith("P") && body.endsWith("W")) {
            val weeks = body.removePrefix("P").removeSuffix("W").toLong()
            return Duration.ofDays(7 * weeks * sign)
        }
        // Split P[n]D and T[n]H[n]M[n]S — Duration handles the time part; days handled via Period→days.
        val datePart = body.removePrefix("P").substringBefore('T')
        val days = datePart.removeSuffix("D").toLongOrNull()?.takeIf { datePart.endsWith("D") } ?: 0L
        val timePart = if (body.contains('T')) "PT" + body.substringAfter('T') else "PT0S"
        val timeDuration = if (timePart == "PT") Duration.ZERO else Duration.parse(timePart)
        return Duration.ofDays(days).plus(timeDuration).multipliedBy(sign.toLong())
    }

    /** RFC-5545 line unfolding: a line beginning with SPACE or TAB continues the previous one. */
    private fun unfold(ics: String): List<String> {
        val raw = ics.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<String>()
        for (line in raw) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + line.substring(1)
            } else {
                out.add(line)
            }
        }
        return out
    }

    private fun textOfChild(node: org.w3c.dom.Node, localName: String): String? {
        val children = (node as? org.w3c.dom.Element)?.getElementsByTagNameNS("*", localName) ?: return null
        return if (children.length > 0) children.item(0).textContent else null
    }

    private fun hardenedBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }.newDocumentBuilder()
}
