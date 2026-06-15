package com.qleex.security

import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RolePermissionsTest {

    @Test
    fun `CLIENT has no permissions`() {
        assertTrue(RolePermissions.forRole(Role.CLIENT).isEmpty())
    }

    @Test
    fun `MASTER has no permissions`() {
        assertTrue(RolePermissions.forRole(Role.MASTER).isEmpty())
    }

    @Test
    fun `SUPPORT has VIEW_USERS but not CHANGE_USER_ROLE`() {
        val perms = RolePermissions.forRole(Role.SUPPORT)
        assertTrue(Permission.VIEW_USERS in perms)
        assertFalse(Permission.CHANGE_USER_ROLE in perms)
    }

    @Test
    fun `SUPPORT cannot force-capture or cancel payments`() {
        val perms = RolePermissions.forRole(Role.SUPPORT)
        assertFalse(Permission.FORCE_CAPTURE in perms)
        assertFalse(Permission.FORCE_CANCEL in perms)
    }

    @Test
    fun `SUPPORT has ticket permissions`() {
        val perms = RolePermissions.forRole(Role.SUPPORT)
        assertTrue(Permission.VIEW_TICKETS in perms)
        assertTrue(Permission.REPLY_TICKET in perms)
        assertTrue(Permission.CHANGE_TICKET_STATUS in perms)
    }

    @Test
    fun `FINANCE has payment write permissions`() {
        val perms = RolePermissions.forRole(Role.FINANCE)
        assertTrue(Permission.FORCE_CAPTURE in perms)
        assertTrue(Permission.FORCE_CANCEL in perms)
        assertTrue(Permission.VIEW_STUCK_PAYMENTS in perms)
        assertTrue(Permission.RETRY_PAYOUT in perms)
    }

    @Test
    fun `FINANCE cannot change user roles or view analytics`() {
        val perms = RolePermissions.forRole(Role.FINANCE)
        assertFalse(Permission.CHANGE_USER_ROLE in perms)
        assertFalse(Permission.VIEW_ANALYTICS in perms)
        assertFalse(Permission.VIEW_TICKETS in perms)
    }

    @Test
    fun `ADMIN has analytics and audit but not force-capture`() {
        val perms = RolePermissions.forRole(Role.ADMIN)
        assertTrue(Permission.VIEW_ANALYTICS in perms)
        assertTrue(Permission.VIEW_AUDIT_LOG in perms)
        assertFalse(Permission.FORCE_CAPTURE in perms)
        assertFalse(Permission.FORCE_CANCEL in perms)
    }

    @Test
    fun `ADMIN cannot change user roles`() {
        val perms = RolePermissions.forRole(Role.ADMIN)
        assertFalse(Permission.CHANGE_USER_ROLE in perms)
    }

    @Test
    fun `ADMIN cannot retry payouts`() {
        val perms = RolePermissions.forRole(Role.ADMIN)
        assertFalse(Permission.RETRY_PAYOUT in perms)
    }

    @Test
    fun `SUPER_ADMIN has all operational permissions`() {
        val perms = RolePermissions.forRole(Role.SUPER_ADMIN)
        assertTrue(Permission.CHANGE_USER_ROLE in perms)
        assertTrue(Permission.FORCE_CAPTURE in perms)
        assertTrue(Permission.FORCE_CANCEL in perms)
        assertTrue(Permission.VIEW_ANALYTICS in perms)
        assertTrue(Permission.VIEW_AUDIT_LOG in perms)
        assertTrue(Permission.VIEW_ACTUATOR in perms)
        assertTrue(Permission.RETRY_PAYOUT in perms)
    }

    @Test
    fun `SUPER_ADMIN does not have EXPORT permissions`() {
        val perms = RolePermissions.forRole(Role.SUPER_ADMIN)
        assertFalse(Permission.EXPORT_USERS in perms)
        assertFalse(Permission.EXPORT_AUDIT_LOG in perms)
        assertFalse(Permission.EXPORT_PAYOUTS in perms)
    }

    @Test
    fun `every Role has an entry in RolePermissions`() {
        Role.entries.forEach { role ->
            assertNotNull(RolePermissions.forRole(role), "Missing RolePermissions entry for $role")
        }
    }

    @Test
    fun `all dangerous permissions are assigned to at least one role`() {
        val allAssigned = Role.entries.flatMap { RolePermissions.forRole(it) }.toSet()
        Permission.DANGEROUS_PERMISSIONS.forEach { perm ->
            assertTrue(perm in allAssigned, "Dangerous permission $perm is not assigned to any role")
        }
    }

    @Test
    fun `MODERATE_MASTERS is granted to SUPPORT, ADMIN and SUPER_ADMIN only`() {
        assertTrue(Permission.MODERATE_MASTERS in RolePermissions.forRole(Role.SUPPORT))
        assertTrue(Permission.MODERATE_MASTERS in RolePermissions.forRole(Role.ADMIN))
        assertTrue(Permission.MODERATE_MASTERS in RolePermissions.forRole(Role.SUPER_ADMIN))
        assertFalse(Permission.MODERATE_MASTERS in RolePermissions.forRole(Role.CLIENT))
        assertFalse(Permission.MODERATE_MASTERS in RolePermissions.forRole(Role.MASTER))
        assertFalse(Permission.MODERATE_MASTERS in RolePermissions.forRole(Role.FINANCE))
    }

    @Test
    fun `isStaff returns correct values`() {
        assertFalse(Role.CLIENT.isStaff)
        assertFalse(Role.MASTER.isStaff)
        assertTrue(Role.SUPPORT.isStaff)
        assertTrue(Role.FINANCE.isStaff)
        assertTrue(Role.ADMIN.isStaff)
        assertTrue(Role.SUPER_ADMIN.isStaff)
    }
}
