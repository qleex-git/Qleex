package com.qleex.masters

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.enums.TaxStatus
import com.qleex.users.enums.UserStatus
import org.springframework.stereotype.Component

/**
 * Single source of truth for "is this master publicly visible?" — the predicate
 * that EVERY public read path (list, detail, slug, slots, next-slot, availability,
 * QR, favorites) must apply so they never disagree (a master shown in one surface
 * and 404-ing in another is the bug class this consolidates).
 *
 * A master is publicly visible iff ALL of:
 *  1. `isActive` — the master hasn't self-deactivated their profile.
 *  2. `user.status == ACTIVE` — the owning account is not BANNED / SUSPENDED /
 *     PENDING_DELETION / DELETED.
 *  3. `moderationStatus == APPROVED` — DRAFT / PENDING / REJECTED / BLOCKED /
 *     PAUSED are all hidden from the public feed.
 *  4. tax gate — when `app.masters.catalog.require-tax-declaration` is ON, a
 *     master who hasn't declared a tax form (`taxStatus == NOT_SET`) is hidden.
 *
 * **MUST stay in lockstep with the SQL list query**
 * [com.qleex.masters.repository.MasterProfileRepository.searchMasters], whose
 * WHERE clause encodes the identical predicate:
 * ```
 *   WHERE mp.is_active = true
 *     AND u.status = 'ACTIVE'
 *     AND mp.moderation_status = 'APPROVED'
 *     AND (:requireTax = false OR mp.tax_status != 'NOT_SET')
 * ```
 * If you change one, change the other (and [com.qleex.seo.SitemapService]).
 */
@Component
class MasterVisibilityPolicy(
    private val catalogProperties: MasterCatalogProperties,
) {
    fun isPubliclyVisible(profile: MasterProfile): Boolean =
        profile.isActive &&
            profile.user.status == UserStatus.ACTIVE &&
            profile.moderationStatus == MasterModerationStatus.APPROVED &&
            (!catalogProperties.requireTaxDeclaration || profile.taxStatus != TaxStatus.NOT_SET)
}
