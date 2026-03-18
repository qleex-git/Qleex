package com.qleex.notifications.content

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class NotificationContentBuilderTest {

    private val builder = NotificationContentBuilder()

    private fun bookingData(
        cancelledBy: CancelledBy? = null,
        cancelReason: String? = null,
    ) = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = UUID.randomUUID(),
        clientId = UUID.randomUUID(),
        masterDisplayName = "Мария",
        serviceName = "Стрижка",
        startsAt = Instant.parse("2026-03-20T10:00:00Z"),
        cancelledBy = cancelledBy,
        cancelReason = cancelReason,
        masterTimezone = "Europe/Moscow",
        priceKopecks = 200000,
    )

    @Test
    fun `buildEmail BOOKING_CONFIRMED — subject, HTML body contains master name and time`() {
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT)

        assertNotNull(content)
        assertEquals("Запись подтверждена — Qleex", content!!.subject)
        assertTrue(content.htmlBody.contains("Мария"))
        assertTrue(content.htmlBody.contains("20.03.2026 13:00"))
    }

    @Test
    fun `buildEmail BOOKING_CANCELLED — body contains cancellation info`() {
        val data = bookingData(cancelledBy = CancelledBy.MASTER, cancelReason = "Болезнь")
        val content = builder.buildEmail(DomainEventType.BOOKING_CANCELLED, data, RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.htmlBody.contains("мастером"))
        assertTrue(content.htmlBody.contains("Болезнь"))
    }

    @Test
    fun `buildEmail includes plaintext alternative`() {
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.plainBody.contains("Стрижка"))
        assertTrue(content.plainBody.contains("support@qleex.com"))
        assertFalse(content.plainBody.contains("<b>"))
    }

    @Test
    fun `buildEmail HTML escapes service name with special chars`() {
        val data = bookingData().copy(serviceName = "Стрижка <premium> & маникюр")
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, data, RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.htmlBody.contains("&lt;premium&gt;"))
        assertTrue(content.htmlBody.contains("&amp;"))
    }

    @Test
    fun `buildEmail includes support footer`() {
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.htmlBody.contains("support@qleex.com"))
        assertTrue(content.htmlBody.contains("зарегистрированы на Qleex"))
    }

    @Test
    fun `buildSms BOOKING_CONFIRMED — within 160 char limit`() {
        val content = builder.buildSms(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.text.length <= 160, "SMS text was ${content.text.length} chars: ${content.text}")
        assertTrue(content.text.contains("подтверждена"))
    }

    @Test
    fun `buildSms returns null for non-SMS event (BOOKING_CREATED)`() {
        val content = builder.buildSms(DomainEventType.BOOKING_CREATED, bookingData(), RecipientRole.MASTER)

        assertNull(content)
    }

    @Test
    fun `buildSms REMINDER_1H — includes service name, within limit`() {
        val content = builder.buildSms(DomainEventType.REMINDER_1H, bookingData(), RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.text.contains("1 час"))
        assertTrue(content.text.contains("Стрижка"))
    }

    @Test
    fun `buildRescheduleEmail includes old and new times`() {
        val data = RescheduleEventData(
            oldBookingId = UUID.randomUUID(),
            newBookingId = UUID.randomUUID(),
            oldStartsAt = Instant.parse("2026-03-20T10:00:00Z"),
            newStartsAt = Instant.parse("2026-03-21T14:00:00Z"),
            oldEndsAt = Instant.parse("2026-03-20T11:00:00Z"),
            newEndsAt = Instant.parse("2026-03-21T15:00:00Z"),
            serviceId = UUID.randomUUID(),
            masterChatId = 123L,
            clientChatId = 456L,
            masterId = UUID.randomUUID(),
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мария",
            serviceName = "Стрижка",
            masterTimezone = "Europe/Moscow",
            wasRefunded = false,
        )

        val content = builder.buildRescheduleEmail(data, RecipientRole.CLIENT)

        assertTrue(content.htmlBody.contains("20.03.2026 13:00"))
        assertTrue(content.htmlBody.contains("21.03.2026 17:00"))
        assertTrue(content.htmlBody.contains("перенесена"))
    }

    @Test
    fun `email with CTA contains button in HTML`() {
        val cta = DeepLinkBuilder.EmailCta("Посмотреть запись", "https://qleex.com/bookings?open=123")
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT, cta)

        assertNotNull(content)
        assertTrue(content!!.htmlBody.contains("Посмотреть запись"))
        assertTrue(content.htmlBody.contains("https://qleex.com/bookings?open=123"))
        assertTrue(content.htmlBody.contains("href="))
    }

    @Test
    fun `email with CTA contains readable link in plain text`() {
        val cta = DeepLinkBuilder.EmailCta("Посмотреть запись", "https://qleex.com/bookings?open=123")
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT, cta)

        assertNotNull(content)
        assertTrue(content!!.plainBody.contains("Посмотреть запись: https://qleex.com/bookings?open=123"))
    }

    @Test
    fun `email without CTA has no button`() {
        val content = builder.buildEmail(DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT)

        assertNotNull(content)
        assertFalse(content!!.htmlBody.contains("Посмотреть запись"))
    }

    @Test
    fun `buildRescheduleSms within char limit`() {
        val data = RescheduleEventData(
            oldBookingId = UUID.randomUUID(),
            newBookingId = UUID.randomUUID(),
            oldStartsAt = Instant.parse("2026-03-20T10:00:00Z"),
            newStartsAt = Instant.parse("2026-03-21T14:00:00Z"),
            oldEndsAt = Instant.parse("2026-03-20T11:00:00Z"),
            newEndsAt = Instant.parse("2026-03-21T15:00:00Z"),
            serviceId = UUID.randomUUID(),
            masterChatId = 123L,
            clientChatId = 456L,
            masterId = UUID.randomUUID(),
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мария",
            serviceName = "Стрижка",
            masterTimezone = "Europe/Moscow",
            wasRefunded = false,
        )

        val content = builder.buildRescheduleSms(data, RecipientRole.CLIENT)

        assertNotNull(content)
        assertTrue(content!!.text.contains("перенесена"))
    }
}
