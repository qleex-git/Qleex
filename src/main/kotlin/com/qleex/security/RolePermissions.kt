package com.qleex.security

import com.qleex.security.Permission.ACKNOWLEDGE_ALERTS
import com.qleex.security.Permission.CHANGE_FEE_PROMOTION
import com.qleex.security.Permission.CHANGE_PLATFORM_FEE
import com.qleex.security.Permission.CHANGE_TICKET_STATUS
import com.qleex.security.Permission.CHANGE_USER_ROLE
import com.qleex.security.Permission.CHANGE_USER_STATUS
import com.qleex.security.Permission.FORCE_CANCEL
import com.qleex.security.Permission.FORCE_CAPTURE
import com.qleex.security.Permission.LOG_SECRET_ROTATION
import com.qleex.security.Permission.MANAGE_BOOKINGS
import com.qleex.security.Permission.MANAGE_EMAIL_CAMPAIGNS
import com.qleex.security.Permission.MANAGE_EMAIL_SUPPRESSIONS
import com.qleex.security.Permission.MANAGE_PROMO_CODES
import com.qleex.security.Permission.MANAGE_SALONS
import com.qleex.security.Permission.MANAGE_SERVICE_CATEGORIES
import com.qleex.security.Permission.MANAGE_SUPPORT
import com.qleex.security.Permission.MODERATE_MASTERS
import com.qleex.security.Permission.MODERATE_PORTFOLIO
import com.qleex.security.Permission.MODERATE_REVIEWS
import com.qleex.security.Permission.OVERRIDE_SALON_LIFECYCLE
import com.qleex.security.Permission.REJECT_PAYOUT_SETTINGS
import com.qleex.security.Permission.REPLY_TICKET
import com.qleex.security.Permission.RETRY_PAYOUT
import com.qleex.security.Permission.SEND_AD_HOC_EMAIL
import com.qleex.security.Permission.SET_STAFF_PASSWORD
import com.qleex.security.Permission.SIMULATE_POSTBOX_EVENT
import com.qleex.security.Permission.TOGGLE_FEATURED
import com.qleex.security.Permission.VERIFY_PAYOUT_SETTINGS
import com.qleex.security.Permission.VIEW_ACTUATOR
import com.qleex.security.Permission.VIEW_ANALYTICS
import com.qleex.security.Permission.VIEW_AUDIT_LOG
import com.qleex.security.Permission.VIEW_BOOKINGS_ADMIN
import com.qleex.security.Permission.VIEW_EMAIL_DELIVERIES
import com.qleex.security.Permission.VIEW_LOCATION_QUALITY
import com.qleex.security.Permission.VIEW_MASTERS_ADMIN
import com.qleex.security.Permission.VIEW_PAYMENTS
import com.qleex.security.Permission.VIEW_PAYOUTS
import com.qleex.security.Permission.VIEW_PAYOUT_STATS
import com.qleex.security.Permission.VIEW_PLATFORM_STATS
import com.qleex.security.Permission.VIEW_SALONS_ADMIN
import com.qleex.security.Permission.VIEW_STUCK_PAYMENTS
import com.qleex.security.Permission.VIEW_TICKETS
import com.qleex.security.Permission.VIEW_USERS
import com.qleex.users.enums.Role

object RolePermissions {
    private val mapping: Map<Role, Set<Permission>> = mapOf(
        Role.CLIENT to emptySet(),
        Role.MASTER to emptySet(),
        Role.SUPPORT to setOf(
            VIEW_USERS, VIEW_MASTERS_ADMIN, VIEW_BOOKINGS_ADMIN,
            VIEW_PAYMENTS, VIEW_PAYOUTS,
            VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,
            MODERATE_PORTFOLIO, MODERATE_MASTERS, MODERATE_REVIEWS,
            // F38: SUPPORT needs read-only salon access for ticket triage.
            // Previously gated via the repurposed PERM_VIEW_BOOKINGS_ADMIN.
            VIEW_SALONS_ADMIN,
            // PR-24 §13.2 — first-line support self-serves "what email did
            // user X receive at HH:MM" debugging. Read-only; every access
            // audited.
            VIEW_EMAIL_DELIVERIES,
        ),
        Role.FINANCE to setOf(
            VIEW_PAYMENTS, FORCE_CAPTURE, FORCE_CANCEL, VIEW_STUCK_PAYMENTS,
            VIEW_PAYOUTS, RETRY_PAYOUT, VERIFY_PAYOUT_SETTINGS, REJECT_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,
            CHANGE_PLATFORM_FEE,
        ),
        Role.ADMIN to setOf(
            VIEW_USERS, CHANGE_USER_STATUS, MANAGE_SUPPORT,
            VIEW_MASTERS_ADMIN, CHANGE_PLATFORM_FEE, CHANGE_FEE_PROMOTION, TOGGLE_FEATURED, MODERATE_PORTFOLIO, MODERATE_MASTERS, MANAGE_SERVICE_CATEGORIES,
            VIEW_BOOKINGS_ADMIN, MANAGE_BOOKINGS,
            MANAGE_SALONS, VIEW_SALONS_ADMIN,
            VIEW_PAYMENTS, VIEW_STUCK_PAYMENTS,
            VIEW_PAYOUTS, VERIFY_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,
            VIEW_ANALYTICS, ACKNOWLEDGE_ALERTS,
            VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,
            MODERATE_REVIEWS,
            VIEW_AUDIT_LOG, VIEW_PLATFORM_STATS, VIEW_LOCATION_QUALITY,
            MANAGE_PROMO_CODES, MANAGE_EMAIL_SUPPRESSIONS,
            // PR-23 §13.6 — admin Postbox event simulator. ADMIN can mutate
            // delivery state to test the suppression / engagement pipelines.
            SIMULATE_POSTBOX_EVENT,
            VIEW_EMAIL_DELIVERIES,
            // PR-26 §13.7 — operator-initiated send-from-template. ADMIN can
            // dispatch a real email to a real user with a custom model.
            // Intentionally NOT granted to SUPPORT — the surface is too broad
            // for first-line agents (any template + any model + any user).
            SEND_AD_HOC_EMAIL,
            // PR-§11.5 — admin marketing-stream campaigns. ADMIN only; SUPPORT
            // NEVER granted (10k-recipient blast radius per click).
            MANAGE_EMAIL_CAMPAIGNS,
        ),
        Role.SUPER_ADMIN to setOf(
            VIEW_USERS, CHANGE_USER_ROLE, CHANGE_USER_STATUS, SET_STAFF_PASSWORD, MANAGE_SUPPORT,
            VIEW_MASTERS_ADMIN, CHANGE_PLATFORM_FEE, CHANGE_FEE_PROMOTION, TOGGLE_FEATURED, MODERATE_PORTFOLIO, MODERATE_MASTERS, MANAGE_SERVICE_CATEGORIES,
            VIEW_BOOKINGS_ADMIN, MANAGE_BOOKINGS,
            MANAGE_SALONS, OVERRIDE_SALON_LIFECYCLE, VIEW_SALONS_ADMIN,
            VIEW_PAYMENTS, FORCE_CAPTURE, FORCE_CANCEL, VIEW_STUCK_PAYMENTS,
            VIEW_PAYOUTS, RETRY_PAYOUT, VERIFY_PAYOUT_SETTINGS, REJECT_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,
            VIEW_ANALYTICS, ACKNOWLEDGE_ALERTS,
            VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,
            MODERATE_REVIEWS,
            VIEW_AUDIT_LOG, VIEW_PLATFORM_STATS, VIEW_LOCATION_QUALITY,
            VIEW_ACTUATOR, MANAGE_PROMO_CODES, MANAGE_EMAIL_SUPPRESSIONS,
            LOG_SECRET_ROTATION,
            SIMULATE_POSTBOX_EVENT,
            VIEW_EMAIL_DELIVERIES,
            SEND_AD_HOC_EMAIL,
            MANAGE_EMAIL_CAMPAIGNS,
        ),
    )

    fun forRole(role: Role): Set<Permission> = mapping[role] ?: emptySet()
}
