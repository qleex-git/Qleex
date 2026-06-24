package com.qleex.calendarsync

import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.PiiLocality

/**
 * T2.2 — the 152-ФЗ data-locality gate for calendar PUSH. Personal data of a RU resident must not be
 * transferred to foreign infrastructure, so a Qleex booking pushed to an EXTERNAL calendar may carry
 * the client's name/phone ONLY when that calendar is RU-resident (Yandex 360). For any foreign or
 * unknown calendar (Apple iCloud, Google, a generic CalDAV server we can't vouch for) the pushed event
 * must be an opaque «Занято» block — same time range, zero client PII.
 *
 * This is intentionally a tiny, side-effect-free policy object so the rule is trivially unit-testable
 * and there is exactly ONE place that decides PII exposure. The push builder MUST consult
 * [allowsClientPii] before putting any client detail into a VEVENT.
 */
object CalendarPiiPolicy {

    /**
     * The data-locality of a provider. CONSERVATIVE: only Yandex 360 is treated as RU-resident; every
     * other provider — including a self-hosted generic CalDAV that might in fact be in RU — is FOREIGN
     * unless/until an explicit RU attestation feature is added. Better to under-share than to leak PII
     * abroad.
     */
    fun localityFor(provider: CalendarProvider): PiiLocality = when (provider) {
        CalendarProvider.YANDEX_360 -> PiiLocality.RU_RESIDENT
        CalendarProvider.APPLE_ICLOUD,
        CalendarProvider.GOOGLE,
        CalendarProvider.GENERIC_CALDAV,
        -> PiiLocality.FOREIGN
    }

    /** True only when the destination calendar may legally receive client personal data. */
    fun allowsClientPii(locality: PiiLocality): Boolean = locality == PiiLocality.RU_RESIDENT

    /** Convenience: resolve straight from a provider. */
    fun allowsClientPii(provider: CalendarProvider): Boolean = allowsClientPii(localityFor(provider))

    /**
     * True if [host] is a Yandex-operated CalDAV host. Only Yandex controls `*.yandex.ru` DNS, so an
     * attacker cannot present such a host — this is what lets [CalendarProvider.YANDEX_360]'s RU_RESIDENT
     * locality (and thus client-PII push) be trusted. The connect path rejects a spoofed
     * `provider=YANDEX_360` paired with a foreign `caldavUrl`. [host] must already be lower-cased/ASCII
     * (CalDavUrlGuard normalises it). The leading dot in the suffix blocks `evil-yandex.ru` /
     * `yandex.ru.attacker.com` style lookalikes.
     */
    fun isYandexCalDavHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return h == "caldav.yandex.ru" || h.endsWith(".yandex.ru")
    }

    /** The opaque summary used for any event pushed to a non-RU calendar (no PII). */
    const val OPAQUE_BUSY_SUMMARY: String = "Занято"
}
