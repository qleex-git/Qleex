package com.qleex.notifications.content

import com.qleex.common.outbox.BookingReassignedEventData
import org.springframework.stereotype.Component
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.5 — extracted from NotificationContentBuilder 700-LoC monolith.
 *
 * Booking-reassigned email — single recipient (client). Distinct from
 * reschedule (TIME change for the same stylist): REASSIGNED is a STYLIST
 * change at the same time slot in the same salon. Booking.master (salon
 * owner) and time stay the same; only the named SalonMaster swaps.
 *
 * Returns null when the payload is from a pre-PR-18 publisher (clientId
 * / serviceName / startsAt absent) or when both old + new salon-master
 * names are null (no-op reassign). Defence-in-depth — the publisher
 * should already gate, but a null email here keeps the inbox clean if
 * the gate ever regresses.
 */
@Component
class BookingReassignedContentBuilder(private val pipeline: NotificationRenderPipeline) {

    fun buildBookingReassignedEmail(
        data: BookingReassignedEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        ctaUrl: String,
    ): EmailContent? {
        // Required fields for a coherent body. Pre-PR-18 events lack these
        // and the handler should also early-return — defence-in-depth.
        if (data.clientId == null || data.serviceName == null || data.masterDisplayName == null ||
            data.masterTimezone == null || data.startsAt == null
        ) {
            return null
        }
        // Both names null = no transition to render. Shouldn't happen
        // (publisher gates on dto.salonMasterId having changed), but a
        // belt-and-braces null email here keeps the inbox clean if it does.
        if (data.oldSalonMasterName == null && data.newSalonMasterName == null) {
            return null
        }

        val isEn = locale.language == "en"
        val zone = runCatching { ZoneId.of(data.masterTimezone) }
            .getOrDefault(ZoneId.of("Europe/Moscow"))
        val displayFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(zone)
        val startsAtDisplay = displayFormatter.format(data.startsAt)

        val transitionLine = when {
            data.oldSalonMasterName != null && data.newSalonMasterName != null ->
                "${data.oldSalonMasterName} → ${data.newSalonMasterName}"
            data.newSalonMasterName != null ->
                // PR-18 review-fix MED-3: rephrased to avoid the genitive case
                // declension on the salon-master name. SalonMaster.displayName
                // is a free-text field with no first/last name split, so
                // programmatic Russian declension is not feasible — restructure
                // to a label-form sentence that doesn't require any case at all.
                if (isEn) "New stylist: ${data.newSalonMasterName}"
                else "Новый мастер: ${data.newSalonMasterName}"
            data.oldSalonMasterName != null ->
                if (isEn) "Previous stylist: ${data.oldSalonMasterName} — now unassigned"
                else "Прежний мастер: ${data.oldSalonMasterName} — мастер пока не назначен"
            // both-names-null is unreachable due to the guard above.
            else -> error(
                "unreachable: both salon-master names null — should have returned null at the guard above",
            )
        }

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterDisplayName,
            "startsAtDisplay" to startsAtDisplay,
            "transitionLine" to transitionLine,
        )
        return pipeline.renderTransactional(
            template = "booking-reassigned",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Open booking" else "Открыть бронь",
                url = ctaUrl,
            ),
            extras = extras,
            // BOOKING_REASSIGNED fires in direct response to a salon owner's
            // action — matches the standard user-action-triggered pattern of
            // every other booking-family email. Default AUTO_REPLIED is correct.
        )
    }
}
