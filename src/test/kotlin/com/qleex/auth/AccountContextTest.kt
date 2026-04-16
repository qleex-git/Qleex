package com.qleex.auth

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AccountContextTest {

    @Test
    fun `resolve master host returns MASTER regardless of header`() {
        // Header is intentionally ignored; context derived from Host only
        val result = AccountContext.resolve("CLIENT", "master.qleex.com", null)
        assertEquals(AccountContext.MASTER, result)
    }

    @Test
    fun `resolve no header + master host returns MASTER`() {
        val result = AccountContext.resolve(null, "master.qleex.com", null)
        assertEquals(AccountContext.MASTER, result)
    }

    @Test
    fun `resolve no header + client host returns CLIENT`() {
        val result = AccountContext.resolve(null, "qleex.com", null)
        assertEquals(AccountContext.CLIENT, result)
    }

    @Test
    fun `resolve no header + admin host returns CLIENT default`() {
        val result = AccountContext.resolve(null, "admin.qleex.com", null)
        assertEquals(AccountContext.CLIENT, result)
    }

    @Test
    fun `resolve no header + no host returns CLIENT default`() {
        val result = AccountContext.resolve(null, null, null)
        assertEquals(AccountContext.CLIENT, result)
    }

    @Test
    fun `fromHeader invalid string returns null`() {
        assertNull(AccountContext.fromHeader("INVALID"))
    }

    @Test
    fun `fromHeader CLIENT returns CLIENT`() {
        assertEquals(AccountContext.CLIENT, AccountContext.fromHeader("CLIENT"))
    }

    @Test
    fun `fromHeader MASTER case insensitive`() {
        assertEquals(AccountContext.MASTER, AccountContext.fromHeader("master"))
    }

    @Test
    fun `fromHeader blank returns null`() {
        assertNull(AccountContext.fromHeader(""))
        assertNull(AccountContext.fromHeader("  "))
        assertNull(AccountContext.fromHeader(null))
    }

    @Test
    fun `fromHost master dot prefix returns MASTER`() {
        assertEquals(AccountContext.MASTER, AccountContext.fromHost("master.qleex.com"))
    }

    @Test
    fun `fromHost with port still detects master`() {
        assertEquals(AccountContext.MASTER, AccountContext.fromHost("master.qleex.com:3000"))
    }

    @Test
    fun `fromHost non-master returns null`() {
        assertNull(AccountContext.fromHost("qleex.com"))
        assertNull(AccountContext.fromHost("admin.qleex.com"))
        assertNull(AccountContext.fromHost("localhost"))
    }

    @Test
    fun `resolve origin fallback detects master`() {
        val result = AccountContext.resolve(null, null, "https://master.qleex.com")
        assertEquals(AccountContext.MASTER, result)
    }

    @Test
    fun `toRole CLIENT maps to CLIENT role`() {
        assertEquals(com.qleex.users.enums.Role.CLIENT, AccountContext.CLIENT.toRole())
    }

    @Test
    fun `toRole MASTER maps to MASTER role`() {
        assertEquals(com.qleex.users.enums.Role.MASTER, AccountContext.MASTER.toRole())
    }
}
