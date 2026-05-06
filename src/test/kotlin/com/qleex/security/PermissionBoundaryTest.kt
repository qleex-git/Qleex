package com.qleex.security

import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class PermissionBoundaryTest {

    @Test
    fun `SUPPORT cannot access FORCE_CAPTURE, VIEW_ANALYTICS, VIEW_AUDIT_LOG, CHANGE_USER_ROLE, CHANGE_PLATFORM_FEE`() {
        val perms = RolePermissions.forRole(Role.SUPPORT)
        val denied = setOf(
            Permission.FORCE_CAPTURE, Permission.VIEW_ANALYTICS, Permission.VIEW_AUDIT_LOG,
            Permission.CHANGE_USER_ROLE, Permission.CHANGE_PLATFORM_FEE,
        )
        denied.forEach { assertFalse(it in perms, "SUPPORT should not have $it") }
    }

    @Test
    fun `FINANCE cannot access CHANGE_USER_ROLE, VIEW_ANALYTICS, VIEW_TICKETS, VIEW_AUDIT_LOG, TOGGLE_FEATURED`() {
        val perms = RolePermissions.forRole(Role.FINANCE)
        val denied = setOf(
            Permission.CHANGE_USER_ROLE, Permission.VIEW_ANALYTICS, Permission.VIEW_TICKETS,
            Permission.VIEW_AUDIT_LOG, Permission.TOGGLE_FEATURED,
        )
        denied.forEach { assertFalse(it in perms, "FINANCE should not have $it") }
    }

    @Test
    fun `FINANCE has CHANGE_PLATFORM_FEE but NOT CHANGE_FEE_PROMOTION`() {
        // FINANCE retains CHANGE_PLATFORM_FEE (its existing scope: setting flat
        // commission rates) but is intentionally excluded from CHANGE_FEE_PROMOTION
        // so it cannot grant or extend the 0%-fee promotional window. That is a
        // revenue-impacting decision reserved for ADMIN / SUPER_ADMIN.
        val perms = RolePermissions.forRole(Role.FINANCE)
        assertTrue(Permission.CHANGE_PLATFORM_FEE in perms, "FINANCE keeps the flat-rate permission")
        assertFalse(
            Permission.CHANGE_FEE_PROMOTION in perms,
            "FINANCE must NOT be able to extend / clear fee promotions",
        )
    }

    @Test
    fun `ADMIN and SUPER_ADMIN have CHANGE_FEE_PROMOTION`() {
        assertTrue(Permission.CHANGE_FEE_PROMOTION in RolePermissions.forRole(Role.ADMIN))
        assertTrue(Permission.CHANGE_FEE_PROMOTION in RolePermissions.forRole(Role.SUPER_ADMIN))
    }

    @Test
    fun `ADMIN cannot access FORCE_CAPTURE, FORCE_CANCEL, CHANGE_USER_ROLE, RETRY_PAYOUT, VIEW_ACTUATOR`() {
        val perms = RolePermissions.forRole(Role.ADMIN)
        val denied = setOf(
            Permission.FORCE_CAPTURE, Permission.FORCE_CANCEL, Permission.CHANGE_USER_ROLE,
            Permission.RETRY_PAYOUT, Permission.VIEW_ACTUATOR,
        )
        denied.forEach { assertFalse(it in perms, "ADMIN should not have $it") }
    }

    @Test
    fun `CLIENT has no staff permissions at all`() {
        val perms = RolePermissions.forRole(Role.CLIENT)
        assertTrue(perms.isEmpty(), "CLIENT should have zero permissions")
    }

    @Test
    fun `MASTER has no staff permissions at all`() {
        val perms = RolePermissions.forRole(Role.MASTER)
        assertTrue(perms.isEmpty(), "MASTER should have zero permissions")
    }

    @Test
    fun `SUPER_ADMIN has all operational permissions except EXPORT`() {
        val perms = RolePermissions.forRole(Role.SUPER_ADMIN)
        val allExceptExport = Permission.entries.toSet() - setOf(
            Permission.EXPORT_USERS, Permission.EXPORT_AUDIT_LOG, Permission.EXPORT_PAYOUTS,
        )
        allExceptExport.forEach { assertTrue(it in perms, "SUPER_ADMIN should have $it") }
    }

    @Test
    fun `CLIENT is not staff`() {
        assertFalse(Role.CLIENT.isStaff)
    }

    @Test
    fun `MASTER is not staff`() {
        assertFalse(Role.MASTER.isStaff)
    }

    @ParameterizedTest
    @EnumSource(value = Role::class, names = ["SUPPORT", "FINANCE", "ADMIN", "SUPER_ADMIN"])
    fun `staff roles are marked as staff`(role: Role) {
        assertTrue(role.isStaff)
    }

    @Test
    fun `dangerous permissions are a subset of all permissions`() {
        assertTrue(Permission.DANGEROUS_PERMISSIONS.all { it in Permission.entries })
    }

    @Test
    fun `isDangerousWrite matches companion set`() {
        Permission.entries.forEach { perm ->
            assertEquals(
                perm in Permission.DANGEROUS_PERMISSIONS,
                perm.isDangerousWrite,
                "isDangerousWrite mismatch for $perm"
            )
        }
    }

    @Test
    fun `SUPPORT and FINANCE have disjoint dangerous permissions`() {
        val supportDangerous = RolePermissions.forRole(Role.SUPPORT).filter { it.isDangerousWrite }.toSet()
        val financeDangerous = RolePermissions.forRole(Role.FINANCE).filter { it.isDangerousWrite }.toSet()
        // CHANGE_PLATFORM_FEE is shared — but SUPPORT doesn't have it
        assertTrue(supportDangerous.isEmpty(), "SUPPORT should have no dangerous permissions")
        assertTrue(financeDangerous.isNotEmpty(), "FINANCE should have dangerous permissions")
    }

    @Test
    fun `no role has EXPORT permissions yet`() {
        val exportPerms = setOf(Permission.EXPORT_USERS, Permission.EXPORT_AUDIT_LOG, Permission.EXPORT_PAYOUTS)
        Role.entries.forEach { role ->
            val perms = RolePermissions.forRole(role)
            exportPerms.forEach { assertFalse(it in perms, "$role should not have $it yet") }
        }
    }

    @Test
    fun `ADMIN can change user status but not role`() {
        val perms = RolePermissions.forRole(Role.ADMIN)
        assertTrue(Permission.CHANGE_USER_STATUS in perms)
        assertFalse(Permission.CHANGE_USER_ROLE in perms)
    }

    @Test
    fun `only SUPER_ADMIN can view actuator`() {
        Role.entries.forEach { role ->
            val perms = RolePermissions.forRole(role)
            if (role == Role.SUPER_ADMIN) {
                assertTrue(Permission.VIEW_ACTUATOR in perms)
            } else {
                assertFalse(Permission.VIEW_ACTUATOR in perms, "$role should not have VIEW_ACTUATOR")
            }
        }
    }
}
