package com.qleex.notifications.campaigns

import com.qleex.users.enums.Role
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 B2 — typed shape of `email_campaigns.audience_filter` JSONB.
 *
 * Stored on the entity as an opaque JSON string (B1 contract); parsed
 * into this shape at preview/schedule time by
 * [EmailCampaignService.parseAudienceSpec]. B1 keeps the write-time
 * validation loose ("must be a JSON object") so admins can save partial
 * drafts; the strict semantic check happens here.
 *
 * Hard exclusions applied unconditionally by [AudienceQueryService]
 * regardless of spec (NOT representable on this DTO):
 *  - user.status = 'ACTIVE' (no LOCKED / DELETED users)
 *  - deletion_finalized_at IS NULL (no soft-deleted accounts)
 *  - user must have a verified EMAIL [UserAuthIdentity]
 *  - marketing consent = GRANTED on [ConsentPreferences]
 *  - email NOT on [EmailSuppression] list (HARD_BOUNCE / COMPLAINT / MANUAL)
 *  - no [NotificationCategoryOptOut] for PROMO_CAMPAIGNS
 *
 * Field semantics:
 *  - [roles] — null/empty defaults to [DEFAULT_ROLES] (CLIENT + MASTER).
 *    Staff roles can be specified explicitly but are off-pattern.
 *  - [hasBookings] — null = no filter; true = at least one non-CANCELLED
 *    booking ever; false = zero non-CANCELLED bookings ever.
 *  - [lastBookingAfter] — applied as `EXISTS booking WHERE starts_at > X
 *    AND status != 'CANCELLED'`. Uses appointment date, not booking-
 *    creation date, because marketing wants "recently visited" not
 *    "recently signed up".
 *  - [totalBookingsMin] — `COUNT(non-cancelled bookings) >= N`.
 *  - [registeredAfter] — `users.created_at > X`.
 *  - [userIds] — explicit ID allow-list. When non-null, intersects with
 *    the other filters: a user must match BOTH the criteria AND be in
 *    this list. Primary use case is the prod canary rollout (a tiny
 *    operator-curated list); secondary use is "re-send to N specific
 *    addresses". An empty list is illegal — would produce zero
 *    audience deterministically; the schedule path refuses with
 *    EMAIL_CAMPAIGN_AUDIENCE_OVER_CAP=0 in that case (cleaner than
 *    matching-nothing semantics).
 *
 * Field NOT in this spec but mentioned in the plan: `cities`. Dropped
 * because the [User] entity has no city binding — cities live on
 * [com.qleex.bookings.entity.Booking] only. If city targeting becomes
 * a requirement, plumb city onto User first.
 */
data class AudienceSpec(
    val roles: List<Role>? = null,
    val hasBookings: Boolean? = null,
    val lastBookingAfter: Instant? = null,
    val totalBookingsMin: Int? = null,
    val registeredAfter: Instant? = null,
    val userIds: List<UUID>? = null,
) {
    /**
     * Returns the effective role filter list: explicit non-empty value
     * if given, otherwise [DEFAULT_ROLES] (CLIENT + MASTER). Never an
     * empty list — preventing the "match nothing" foot-gun.
     */
    fun effectiveRoles(): List<Role> = roles?.ifEmpty { null } ?: DEFAULT_ROLES

    companion object {
        /** User-facing roles eligible for marketing campaigns by default. */
        val DEFAULT_ROLES: List<Role> = listOf(Role.CLIENT, Role.MASTER)

        /** Equivalent to the JSON `{}` — no filters set; returns all eligible users. */
        val EMPTY = AudienceSpec()
    }
}
