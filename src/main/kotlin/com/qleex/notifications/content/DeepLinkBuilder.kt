package com.qleex.notifications.content

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

@Component
class DeepLinkBuilder(private val urlProperties: AppUrlProperties) {

    data class EmailCta(val label: String, val url: String)

    fun bookingNotificationLink(role: RecipientRole, bookingId: UUID): String = when (role) {
        RecipientRole.CLIENT -> urlProperties.clientUrl("/bookings?open=$bookingId")
        RecipientRole.MASTER -> urlProperties.masterUrl("/master/bookings?open=$bookingId")
    }

    /** Deep-link to a bookingless pair-chat thread (the inbox opens it by threadId). */
    fun threadChatLink(role: RecipientRole, threadId: UUID): String = when (role) {
        RecipientRole.CLIENT -> urlProperties.clientUrl("/chats?thread=$threadId")
        RecipientRole.MASTER -> urlProperties.masterUrl("/master/chats?thread=$threadId")
    }

    /**
     * Client review-request CTA target: opens the booking sheet AND auto-opens the
     * review form (`review=1`) so "Оставить отзыв" lands directly on the form for a
     * COMPLETED visit — one tap, not two. The FE bookings page reads `review` and
     * passes it to BookingDetailSheet (which no-ops if a review already exists).
     */
    fun reviewLink(bookingId: UUID): String =
        urlProperties.clientUrl("/bookings?open=$bookingId&review=1")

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

    fun waitlistBookingLink(masterProfileId: UUID, slug: String?, date: LocalDate, serviceId: UUID): String =
        bookingPickupLink(masterProfileId, slug, date, serviceId, source = "waitlist")

    /**
     * PR-16 — abandoned-booking recovery deep-link. Same shape as
     * [waitlistBookingLink] but tags the source as `recovery` so analytics
     * can attribute the landing → booking conversion to the recovery email
     * vs the waitlist-slot-available email vs organic discovery.
     */
    fun abandonedBookingRecoveryLink(masterProfileId: UUID, slug: String?, date: LocalDate, serviceId: UUID): String =
        bookingPickupLink(masterProfileId, slug, date, serviceId, source = "recovery")

    /**
     * PR-16 review-fix MED-2: shared helper for the booking-pickup deep-link
     * shape consumed by both waitlist and abandoned-booking-recovery emails.
     * Centralises the URL construction so a future change to the slug/path
     * layout (e.g. adding a `&utm_medium=email` suffix) lands in one place.
     * Kept private; callers go through the named public methods so the
     * `source` value stays explicit at the call site.
     */
    private fun bookingPickupLink(
        masterProfileId: UUID,
        slug: String?,
        date: LocalDate,
        serviceId: UUID,
        source: String,
    ): String {
        val path = if (slug != null) "/masters/$slug" else "/masters/$masterProfileId"
        return urlProperties.clientUrl("$path?date=$date&service=$serviceId&source=$source")
    }

    fun masterProfileUrl(masterId: UUID, slug: String?): String {
        val path = if (slug != null) "/masters/$slug" else "/masters/$masterId"
        return urlProperties.clientUrl(path)
    }

    /**
     * T2.3 — the SHAREABLE booking URL (QR + any backend-emitted share link). Matches what the FE
     * ShareProfileCard builds: the canonical by-slug page `/m/{slug}` with `?source=shared` so a scan /
     * tap is attributed to BookingSource.SHARED (the share-loop growth metric). Slug-less masters fall
     * back to the by-id page (`/m/{slug}` is by-slug only — an id there would 404).
     */
    fun masterShareUrl(masterId: UUID, slug: String?): String {
        val path = if (slug != null) "/m/$slug" else "/masters/$masterId"
        return urlProperties.clientUrl("$path?source=shared")
    }

    fun bookingEmailCta(eventType: DomainEventType, role: RecipientRole, bookingId: UUID): EmailCta {
        val url = bookingNotificationLink(role, bookingId)
        val label = when (eventType) {
            DomainEventType.BOOKING_CANCELLED -> "Посмотреть записи"
            DomainEventType.REVIEW_CREATED -> "Посмотреть отзыв"
            else -> "Посмотреть запись"
        }
        return EmailCta(label, url)
    }

    /**
     * PR-14 — dedicated CTA builder for recurring-series emails. Split out of
     * [bookingEmailCta] (review-fix HIGH-2) because that function's `bookingId`
     * parameter was a copy-paste trap when the third arg was secretly a
     * `seriesId`. The two flows have entirely different routing logic — a
     * series ID is opaque to `/bookings?open=...` and would 404 there.
     *
     * Master-side variants are reachable via [internalRecurringSeriesLink]
     * but no caller exists today (deferred per plan §4 master-side wave).
     */
    fun recurringSeriesEmailCta(eventType: DomainEventType, role: RecipientRole, seriesId: UUID): EmailCta {
        require(
            eventType == DomainEventType.RECURRING_SERIES_CREATED ||
                eventType == DomainEventType.RECURRING_SERIES_CANCELLED,
        ) { "recurringSeriesEmailCta only handles RECURRING_SERIES_* events; got $eventType" }
        val url = internalRecurringSeriesLink(role, seriesId)
        val label = if (eventType == DomainEventType.RECURRING_SERIES_CANCELLED) {
            "Найти другое время"
        } else {
            "Открыть серию"
        }
        return EmailCta(label, url)
    }

    /**
     * PR-14 — recurring series management deep-link. The CANCELLED CTA is
     * "find a different time" semantically, so for both flavours we point at
     * the client's recurring-series tab rather than a series-detail route
     * (which doesn't exist on qleex-web today). Master-side variants are
     * deferred per plan §4 — the `MASTER` arm is pre-provisioned for the
     * §4 wave and has no caller today; review-fix LOW-2 narrowed visibility
     * to `internal` so an external caller cannot accidentally use the
     * untested branch.
     */
    internal fun internalRecurringSeriesLink(role: RecipientRole, seriesId: UUID): String = when (role) {
        RecipientRole.CLIENT -> urlProperties.clientUrl("/profile/recurring?series=$seriesId")
        RecipientRole.MASTER -> urlProperties.masterUrl("/master/recurring?series=$seriesId")
    }

    /**
     * PR-15 — master's "today's bookings" view. Used by the daily-summary
     * email CTA. The `?date=...` param lets the master bookings page open
     * directly to the digest day instead of the default landing.
     */
    fun masterBookingsForDay(date: LocalDate): String =
        urlProperties.masterUrl("/master/bookings?date=$date")

    // ── Master self-service surfaces (moderation / content notifications) ────
    /** Master's own profile landing. */
    fun masterProfileHome(): String = urlProperties.masterUrl("/profile")

    /**
     * Master's profile page (CTA for "fix your profile" after rejection / content removal).
     * The master host has no `/profile/edit` route — editing happens on `/profile`
     * (→ `/master/profile`), so this points there to avoid a 404.
     */
    fun masterProfileEdit(): String = urlProperties.masterUrl("/profile")

    /** Master help/support surface (CTA for moderation-decision appeals). */
    fun masterHelp(): String = urlProperties.masterUrl("/help")
}
