package com.qleex.admin.audit

import com.qleex.payments.PaymentDisplayFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure renderer that turns an [AuditEventDescriptor] template + resolved reference names
 * + raw metadata into a human sentence. No repositories, no I/O — fully unit-testable.
 *
 * Placeholder rules ({key}):
 *  - `actor`            -> [actorName] (falls back to "Система")
 *  - a key in [refNames]-> the resolved entity name; if the name is null/blank the raw id
 *                          is shortened to `#12345678` so the operator can still search
 *  - any other key      -> the raw metadata value, with ISO-8601 datetimes localised to
 *                          Moscow time and `*Kopecks` amounts rendered as rubles
 *  - a key absent from metadata -> "—"
 */
object AuditTitleRenderer {

    private val PLACEHOLDER = Regex("""\{([a-zA-Z_][a-zA-Z0-9_]*)}""")
    private val ISO_DATETIME =
        Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2})?(\.\d+)?(Z|[+-]\d{2}:\d{2})$""")
    private val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")
    private val TIME_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm", Locale("ru"))

    /**
     * @param refNames Resolved names for every ref key declared by the descriptor
     *        (value may be null when the entity was deleted / not found). Membership of a
     *        key in this map is what marks it as a reference rather than a plain value.
     */
    fun render(
        template: String,
        actorName: String?,
        metadata: Map<String, Any?>,
        refNames: Map<String, String?>,
    ): String = PLACEHOLDER.replace(template) { match ->
        val key = match.groupValues[1]
        when {
            key == "actor" -> actorName?.takeIf { it.isNotBlank() } ?: "Система"
            refNames.containsKey(key) ->
                refNames[key]?.takeIf { it.isNotBlank() }
                    ?: metadata[key]?.toString()?.let(::shortId)
                    ?: "—"
            else -> formatValue(key, metadata[key])
        }
    }

    private fun formatValue(key: String, value: Any?): String {
        if (value == null) return "—"
        val text = value.toString()
        if (value is String && ISO_DATETIME.matches(text)) return formatMoscow(text)
        if (key.endsWith("Kopecks")) {
            val kopecks = (value as? Number)?.toLong() ?: text.toLongOrNull()
            if (kopecks != null) return PaymentDisplayFormatter.formatRub(kopecks)
        }
        return text
    }

    private fun formatMoscow(iso: String): String =
        runCatching { Instant.parse(iso).atZone(MOSCOW).format(TIME_FORMAT) + " МСК" }
            .getOrDefault(iso)

    private fun shortId(id: String): String = "#" + id.take(8)
}
