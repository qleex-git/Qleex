package com.qleex.calendarsync

import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.PiiLocality
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CalendarPiiPolicyTest {

    @Test
    fun `Yandex 360 is RU-resident and may receive client PII`() {
        assertEquals(PiiLocality.RU_RESIDENT, CalendarPiiPolicy.localityFor(CalendarProvider.YANDEX_360))
        assertTrue(CalendarPiiPolicy.allowsClientPii(CalendarProvider.YANDEX_360))
    }

    @Test
    fun `Apple, Google and generic CalDAV are FOREIGN and must NOT receive client PII (152-ФЗ)`() {
        for (provider in listOf(CalendarProvider.APPLE_ICLOUD, CalendarProvider.GOOGLE, CalendarProvider.GENERIC_CALDAV)) {
            assertEquals(PiiLocality.FOREIGN, CalendarPiiPolicy.localityFor(provider), "$provider must be FOREIGN")
            assertFalse(CalendarPiiPolicy.allowsClientPii(provider), "$provider must not allow client PII")
        }
    }

    @Test
    fun `allowsClientPii keys strictly on RU residency`() {
        assertTrue(CalendarPiiPolicy.allowsClientPii(PiiLocality.RU_RESIDENT))
        assertFalse(CalendarPiiPolicy.allowsClientPii(PiiLocality.FOREIGN))
    }

    @Test
    fun `isYandexCalDavHost accepts only Yandex hosts (152-ФЗ PII pin against provider spoofing)`() {
        // Real Yandex CalDAV hosts → trusted (Yandex controls *.yandex.ru DNS).
        assertTrue(CalendarPiiPolicy.isYandexCalDavHost("caldav.yandex.ru"))
        assertTrue(CalendarPiiPolicy.isYandexCalDavHost("CalDAV.Yandex.RU"))
        assertTrue(CalendarPiiPolicy.isYandexCalDavHost("caldav.yandex.ru."))
        assertTrue(CalendarPiiPolicy.isYandexCalDavHost("sub.yandex.ru"))
        // Spoof vectors — these are exactly the PII-leak attempts the gate must reject.
        assertFalse(CalendarPiiPolicy.isYandexCalDavHost("caldav.icloud.com"))
        assertFalse(CalendarPiiPolicy.isYandexCalDavHost("attacker.com"))
        assertFalse(CalendarPiiPolicy.isYandexCalDavHost("caldav.yandex.ru.attacker.com"))
        assertFalse(CalendarPiiPolicy.isYandexCalDavHost("evil-yandex.ru"))
        assertFalse(CalendarPiiPolicy.isYandexCalDavHost("yandex.ru.evil.com"))
    }

    @Test
    fun `every provider resolves to a locality (exhaustive — a new provider must declare residency)`() {
        for (provider in CalendarProvider.entries) {
            // localityFor is exhaustive (no else) → this just guards that the mapping never NPEs and
            // that adding a provider forces a conscious RU-vs-foreign decision.
            assertEquals(
                CalendarPiiPolicy.allowsClientPii(provider),
                CalendarPiiPolicy.localityFor(provider) == PiiLocality.RU_RESIDENT,
            )
        }
    }
}
