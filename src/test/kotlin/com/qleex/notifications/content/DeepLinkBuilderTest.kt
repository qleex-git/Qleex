package com.qleex.notifications.content

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class DeepLinkBuilderTest {

    private val urlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )
    private val builder = DeepLinkBuilder(urlProperties)

    private val bookingId = UUID.randomUUID()
    private val ticketId = UUID.randomUUID()

    @Test
    fun `bookingNotificationLink CLIENT builds correct URL`() {
        val url = builder.bookingNotificationLink(RecipientRole.CLIENT, bookingId)
        assertEquals("https://qleex.com/bookings?open=$bookingId", url)
    }

    @Test
    fun `bookingNotificationLink MASTER builds correct URL`() {
        val url = builder.bookingNotificationLink(RecipientRole.MASTER, bookingId)
        assertEquals("https://master.qleex.com/master/bookings?open=$bookingId", url)
    }

    @Test
    fun `reviewLink builds the client booking URL with review=1 so the CTA opens the review form`() {
        val url = builder.reviewLink(bookingId)
        assertEquals("https://qleex.com/bookings?open=$bookingId&review=1", url)
    }

    @Test
    fun `masterShareUrl uses the by-slug page with source=shared (T2_3 attribution)`() {
        val masterId = UUID.randomUUID()
        assertEquals("https://qleex.com/m/anna-nails?source=shared", builder.masterShareUrl(masterId, "anna-nails"))
    }

    @Test
    fun `masterShareUrl falls back to the by-id page when the master has no slug`() {
        val masterId = UUID.randomUUID()
        assertEquals("https://qleex.com/masters/$masterId?source=shared", builder.masterShareUrl(masterId, null))
    }

    @Test
    fun `ticketNotificationLink CLIENT builds correct URL`() {
        val url = builder.ticketNotificationLink(RecipientRole.CLIENT, ticketId)
        assertEquals("https://qleex.com/tickets/$ticketId", url)
    }

    @Test
    fun `ticketNotificationLink MASTER builds correct URL`() {
        val url = builder.ticketNotificationLink(RecipientRole.MASTER, ticketId)
        assertEquals("https://master.qleex.com/master/tickets/$ticketId", url)
    }

    @Test
    fun `bookingEmailCta BOOKING_CANCELLED label is Посмотреть записи`() {
        val cta = builder.bookingEmailCta(DomainEventType.BOOKING_CANCELLED, RecipientRole.CLIENT, bookingId)
        assertEquals("Посмотреть записи", cta.label)
    }

    @Test
    fun `bookingEmailCta BOOKING_CONFIRMED label is Посмотреть запись`() {
        val cta = builder.bookingEmailCta(DomainEventType.BOOKING_CONFIRMED, RecipientRole.CLIENT, bookingId)
        assertEquals("Посмотреть запись", cta.label)
    }

    @Test
    fun `CLIENT booking link path matches frontend targetToPath semantics`() {
        val url = builder.bookingNotificationLink(RecipientRole.CLIENT, bookingId)
        assertTrue(url.contains("/bookings?open="))
    }

    @Test
    fun `MASTER booking link path matches frontend targetToPath semantics`() {
        val url = builder.bookingNotificationLink(RecipientRole.MASTER, bookingId)
        assertTrue(url.contains("/master/bookings?open="))
    }
}
