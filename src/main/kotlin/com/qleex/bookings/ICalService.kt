package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Service
class ICalService(private val clock: Clock) {

    fun generateIcs(booking: Booking): ByteArray {
        val sb = StringBuilder()
        sb.appendLine("BEGIN:VCALENDAR")
        sb.appendLine("VERSION:2.0")
        sb.appendLine("PRODID:-//Qleex//Booking//RU")
        sb.appendLine("CALSCALE:GREGORIAN")
        sb.appendLine("METHOD:PUBLISH")
        sb.appendLine("BEGIN:VEVENT")
        appendProperty(sb, "UID", "${booking.id}@qleex.com")
        appendProperty(sb, "DTSTAMP", formatUtc(Instant.now(clock)))
        appendProperty(sb, "DTSTART", formatUtc(booking.startsAt))
        appendProperty(sb, "DTEND", formatUtc(booking.endsAt))

        val bookingRef = BookingNumberFormatter.format(booking.bookingNumber)
        appendProperty(sb, "SUMMARY", "${booking.service.name} — $bookingRef")

        val location = buildString {
            append(booking.master.address ?: booking.master.city)
            append(", ")
            append(booking.master.displayName)
        }
        appendProperty(sb, "LOCATION", location)

        val description = buildString {
            append("Мастер: ${booking.master.displayName}")
            append("\\nЗапись: $bookingRef")
            if (booking.clientRequest != null) {
                append("\\nПожелания: ${booking.clientRequest}")
            }
        }
        appendProperty(sb, "DESCRIPTION", description)

        sb.appendLine("STATUS:CONFIRMED")
        sb.appendLine("END:VEVENT")
        sb.appendLine("END:VCALENDAR")

        // Convert to CRLF line endings as required by RFC 5545
        return sb.toString().replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
    }

    private fun appendProperty(sb: StringBuilder, name: String, value: String) {
        val escaped = escapeText(value)
        val line = "$name:$escaped"
        sb.appendLine(foldLine(line))
    }

    private fun escapeText(text: String): String =
        text.replace("\r\n", " ")
            .replace("\r", " ")
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace("\n", "\\n")

    private fun foldLine(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= 75) return line
        val sb = StringBuilder()
        var byteCount = 0
        var first = true
        for (ch in line) {
            val charBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (byteCount + charBytes > (if (first) 75 else 74)) {
                sb.append("\n ")
                byteCount = 1 // space counts
                first = false
            }
            sb.append(ch)
            byteCount += charBytes
        }
        return sb.toString()
    }

    private fun formatUtc(instant: Instant): String =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC)
            .format(instant)
}
