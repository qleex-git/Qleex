package com.qleex.users.enums

enum class Role {
    CLIENT, MASTER, SUPPORT, FINANCE, ADMIN, SUPER_ADMIN;

    val isStaff: Boolean get() = this in STAFF_ROLES

    /**
     * Privilege rank for hierarchy guards (admin session management, dual-control stale-request
     * guard). Higher = more privileged. Single source of truth — the FE mirrors this in sessionRank.
     */
    val rank: Int get() = when (this) {
        SUPER_ADMIN -> 4
        ADMIN, FINANCE -> 3
        SUPPORT -> 2
        CLIENT, MASTER -> 1
    }

    companion object {
        val STAFF_ROLES = setOf(SUPPORT, FINANCE, ADMIN, SUPER_ADMIN)
    }
}
