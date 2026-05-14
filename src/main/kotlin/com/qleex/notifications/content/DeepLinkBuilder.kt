package com.qleex.notifications.content

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class DeepLinkBuilder(private val urlProperties: AppUrlProperties) {

    data class EmailCta(val label: String, val url: String)

    fun bookingNotificationLink(role: RecipientRole, bookingId: UUID): String = when (role) {
        RecipientRole.CLIENT -> urlProperties.clientUrl("/bookings?open=$bookingId")
        RecipientRole.MASTER -> urlProperties.masterUrl("/master/bookings?open=$bookingId")
    }

    fun ticketNotificationLink(role: RecipientRole, ticketId: UUID): String = when (role) {
        RecipientRole.CLIENT -> urlProperties.clientUrl("/tickets/$ticketId")
        RecipientRole.MASTER -> urlProperties.masterUrl("/master/tickets/$ticketId")
    }

    fun masterProfileLink(masterId: UUID, slug: String?, rebookServiceId: UUID? = null): String {
        val path = if (slug != null) "/masters/$slug" else "/masters/$masterId"
        val params = buildList {
            add("rebook=1")
            if (rebookServiceId != null) add("service=$rebookServiceId")
        }.joinToString("&")
        return urlProperties.clientUrl("$path?$params")
    }

    fun waitlistBookingLink(masterProfileId: UUID, slug: String?, date: java.time.LocalDate, serviceId: UUID): String {
        val path = if (slug != null) "/masters/$slug" else "/masters/$masterProfileId"
        return urlProperties.clientUrl("$path?date=$date&service=$serviceId&source=waitlist")
    }

    fun masterProfileUrl(masterId: UUID, slug: String?): String {
        val path = if (slug != null) "/masters/$slug" else "/masters/$masterId"
        return urlProperties.clientUrl(path)
    }

    fun bookingEmailCta(eventType: DomainEventType, role: RecipientRole, bookingId: UUID): EmailCta {
        // PR-14 — recurring-series CTAs go to the series-management surface,
        // not the per-booking detail page. The series ID is opaque to the
        // bookings page; routing there would 404.
        if (eventType == DomainEventType.RECURRING_SERIES_CREATED ||
            eventType == DomainEventType.RECURRING_SERIES_CANCELLED
        ) {
            val url = recurringSeriesLink(role, bookingId)
            val label = if (eventType == DomainEventType.RECURRING_SERIES_CANCELLED) {
                "Найти другое время"
            } else {
                "Открыть серию"
            }
            return EmailCta(label, url)
        }
        val url = bookingNotificationLink(role, bookingId)
        val label = when (eventType) {
            DomainEventType.BOOKING_CANCELLED -> "Посмотреть записи"
            DomainEventType.REVIEW_CREATED -> "Посмотреть отзыв"
            else -> "Посмотреть запись"
        }
        return EmailCta(label, url)
    }

    /**
     * PR-14 — recurring series management deep-link. The CANCELLED CTA is
     * "find a different time" semantically, so for both flavours we point at
     * the client's recurring-series tab rather than a series-detail route
     * (which doesn't exist on qleex-web today). Master-side variants are
     * deferred per plan §4.
     */
    fun recurringSeriesLink(role: RecipientRole, seriesId: UUID): String = when (role) {
        RecipientRole.CLIENT -> urlProperties.clientUrl("/profile/recurring?series=$seriesId")
        RecipientRole.MASTER -> urlProperties.masterUrl("/master/recurring?series=$seriesId")
    }
}
