package com.qleex.calendarsync.caldav

import com.qleex.calendarsync.CalendarSyncEncryptionService
import com.qleex.calendarsync.CalendarSyncPort
import com.qleex.calendarsync.ExternalBusyInterval
import com.qleex.calendarsync.OutboundCalendarEvent
import com.qleex.calendarsync.PushResult
import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.common.exception.BusinessRuleException
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId

/**
 * T2.2 — CalDAV-over-Basic-auth implementation of [CalendarSyncPort] for Yandex 360 / Apple iCloud /
 * generic CalDAV. Decrypts the account credential here (the boundary that actually talks to the external
 * server) and delegates the wire work to [CalDavClient] / [CalDavResponseParser]. Google (OAuth) is NOT
 * supported by this port — [supports] returns false for it.
 */
@Component
class CalDavCalendarSyncPort(
    private val client: CalDavClient,
    private val encryption: CalendarSyncEncryptionService,
) : CalendarSyncPort {

    override fun supports(provider: CalendarProvider): Boolean = provider in CALDAV_PROVIDERS

    override fun pullBusy(
        account: CalendarSyncAccount,
        from: Instant,
        to: Instant,
        fallbackZone: ZoneId,
    ): List<ExternalBusyInterval> {
        val url = requireUrl(account)
        val xml = client.reportBusy(url, account.username.orEmpty(), secret(account), from, to)
        return CalDavResponseParser.parseBusyIntervals(xml, fallbackZone)
    }

    override fun pushEvent(account: CalendarSyncAccount, event: OutboundCalendarEvent): PushResult {
        val url = requireUrl(account)
        val etag = client.putEvent(url, account.username.orEmpty(), secret(account), event.externalUid, OutboundEventIcs.build(event))
        return PushResult(externalUid = event.externalUid, etag = etag)
    }

    override fun deleteEvent(account: CalendarSyncAccount, externalUid: String) {
        client.deleteEvent(requireUrl(account), account.username.orEmpty(), secret(account), externalUid)
    }

    private fun secret(account: CalendarSyncAccount): String = encryption.decrypt(account.secretEncrypted)

    private fun requireUrl(account: CalendarSyncAccount): String {
        val url = account.caldavUrl?.takeIf { it.isNotBlank() }
            ?: throw CalDavException("CalDAV account ${account.id} has no collection URL")
        // Re-validate immediately before each fetch — closes the long DNS-rebinding window (host resolved
        // public at connect-time, then repointed to a private/metadata IP before a later scheduled sync).
        try {
            CalDavUrlGuard.validate(url)
        } catch (e: BusinessRuleException) {
            throw CalDavException("CalDAV URL re-validation failed: ${e.message}", e)
        }
        return url
    }

    companion object {
        private val CALDAV_PROVIDERS = setOf(
            CalendarProvider.YANDEX_360,
            CalendarProvider.APPLE_ICLOUD,
            CalendarProvider.GENERIC_CALDAV,
        )
    }
}
