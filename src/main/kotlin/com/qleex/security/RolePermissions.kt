package com.qleex.security

import com.qleex.security.Permission.*
import com.qleex.users.enums.Role

object RolePermissions {
    private val mapping: Map<Role, Set<Permission>> = mapOf(
        Role.CLIENT to emptySet(),
        Role.MASTER to emptySet(),
        Role.SUPPORT to setOf(
            VIEW_USERS, VIEW_MASTERS_ADMIN, VIEW_BOOKINGS_ADMIN,
            VIEW_PAYMENTS, VIEW_PAYOUTS,
            VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,
            MODERATE_PORTFOLIO,
        ),
        Role.FINANCE to setOf(
            VIEW_PAYMENTS, FORCE_CAPTURE, FORCE_CANCEL, VIEW_STUCK_PAYMENTS,
            VIEW_PAYOUTS, RETRY_PAYOUT, VERIFY_PAYOUT_SETTINGS, REJECT_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,
            CHANGE_PLATFORM_FEE,
        ),
        Role.ADMIN to setOf(
            VIEW_USERS, CHANGE_USER_STATUS,
            VIEW_MASTERS_ADMIN, CHANGE_PLATFORM_FEE, TOGGLE_FEATURED, MODERATE_PORTFOLIO,
            VIEW_BOOKINGS_ADMIN,
            VIEW_PAYMENTS, VIEW_STUCK_PAYMENTS,
            VIEW_PAYOUTS, VERIFY_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,
            VIEW_ANALYTICS,
            VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,
            VIEW_AUDIT_LOG, VIEW_PLATFORM_STATS,
        ),
        Role.SUPER_ADMIN to setOf(
            VIEW_USERS, CHANGE_USER_ROLE, CHANGE_USER_STATUS,
            VIEW_MASTERS_ADMIN, CHANGE_PLATFORM_FEE, TOGGLE_FEATURED, MODERATE_PORTFOLIO,
            VIEW_BOOKINGS_ADMIN,
            VIEW_PAYMENTS, FORCE_CAPTURE, FORCE_CANCEL, VIEW_STUCK_PAYMENTS,
            VIEW_PAYOUTS, RETRY_PAYOUT, VERIFY_PAYOUT_SETTINGS, REJECT_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,
            VIEW_ANALYTICS,
            VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,
            VIEW_AUDIT_LOG, VIEW_PLATFORM_STATS,
            VIEW_ACTUATOR,
        ),
    )

    fun forRole(role: Role): Set<Permission> = mapping[role] ?: emptySet()
}
