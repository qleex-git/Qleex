package com.qleex.users.enums

enum class Role {
    CLIENT, MASTER, SUPPORT, FINANCE, ADMIN, SUPER_ADMIN;

    val isStaff: Boolean get() = this in STAFF_ROLES

    companion object {
        val STAFF_ROLES = setOf(SUPPORT, FINANCE, ADMIN, SUPER_ADMIN)
    }
}
