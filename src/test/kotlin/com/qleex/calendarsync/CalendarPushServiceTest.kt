package com.qleex.calendarsync

import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.PiiLocality
import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import com.qleex.calendarsync.repository.CalendarSyncAccountRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class CalendarPushServiceTest {

    private val accountRepository = mock<CalendarSyncAccountRepository>()
    private val port = mock<CalendarSyncPort>()
    private val properties = CalendarSyncProperties(enabled = true)
    private val service = CalendarPushService(accountRepository, listOf(port), properties, SimpleMeterRegistry())

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private fun account(provider: CalendarProvider, locality: PiiLocality) = CalendarSyncAccount(
        masterId = masterId, provider = provider, piiLocality = locality,
        direction = SyncDirection.BOTH, secretEncrypted = "enc", caldavUrl = "https://dav",
        id = UUID.randomUUID(),
    )

    private fun info() = PushBookingInfo(
        masterProfileId = masterId, bookingId = UUID.fromString("00000000-0000-0000-0000-0000000000aa"),
        startsAt = Instant.parse("2026-01-15T10:00:00Z"), endsAt = Instant.parse("2026-01-15T11:00:00Z"),
        serviceName = "Маникюр", clientName = "Анна",
    )

    @Test
    fun `RU-resident calendar receives the client name (PII allowed)`() {
        whenever(accountRepository.findAllByMasterId(masterId)).thenReturn(listOf(account(CalendarProvider.YANDEX_360, PiiLocality.RU_RESIDENT)))
        whenever(port.supports(any())).doReturn(true)
        whenever(port.pushEvent(any(), any())).doReturn(PushResult("qleex-booking-x"))

        service.pushBooking(info())

        val captor = argumentCaptor<OutboundCalendarEvent>()
        verify(port).pushEvent(any(), captor.capture())
        assertTrue(captor.firstValue.summary.contains("Анна"), "RU push must include the client name")
        assertTrue(captor.firstValue.summary.contains("Маникюр"))
        assertEquals("qleex-booking-00000000-0000-0000-0000-0000000000aa", captor.firstValue.externalUid)
    }

    @Test
    fun `FOREIGN calendar gets an opaque busy block with NO client PII (152-ФЗ)`() {
        whenever(accountRepository.findAllByMasterId(masterId)).thenReturn(listOf(account(CalendarProvider.APPLE_ICLOUD, PiiLocality.FOREIGN)))
        whenever(port.supports(any())).doReturn(true)
        whenever(port.pushEvent(any(), any())).doReturn(PushResult("qleex-booking-x"))

        service.pushBooking(info())

        val captor = argumentCaptor<OutboundCalendarEvent>()
        verify(port).pushEvent(any(), captor.capture())
        assertEquals(CalendarPiiPolicy.OPAQUE_BUSY_SUMMARY, captor.firstValue.summary)
        assertTrue(!captor.firstValue.summary.contains("Анна"), "FOREIGN push must NOT leak the client name")
        assertNull(captor.firstValue.description, "FOREIGN push must carry no description PII")
    }

    @Test
    fun `does nothing when the feature is disabled`() {
        val disabled = CalendarPushService(accountRepository, listOf(port), CalendarSyncProperties(enabled = false), SimpleMeterRegistry())
        disabled.pushBooking(info())
        verify(accountRepository, never()).findAllByMasterId(any())
    }

    @Test
    fun `skips PULL-only accounts on push`() {
        val pullOnly = CalendarSyncAccount(
            masterId = masterId, provider = CalendarProvider.YANDEX_360, piiLocality = PiiLocality.RU_RESIDENT,
            direction = SyncDirection.PULL, secretEncrypted = "enc", caldavUrl = "https://dav", id = UUID.randomUUID(),
        )
        whenever(accountRepository.findAllByMasterId(masterId)).thenReturn(listOf(pullOnly))

        service.pushBooking(info())

        verify(port, never()).pushEvent(any(), any())
    }
}
