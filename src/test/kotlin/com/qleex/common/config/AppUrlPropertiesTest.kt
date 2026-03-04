package com.qleex.common.config

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AppUrlPropertiesTest {

    @AfterEach
    fun resetProfile() {
        System.clearProperty("spring.profiles.active")
    }

    private fun localProfile() {
        System.setProperty("spring.profiles.active", "local")
    }

    private fun prodProfile() {
        System.setProperty("spring.profiles.active", "prod")
    }

    // --- validate: local profile ---

    @Test
    fun `validate passes with http in local profile`() {
        localProfile()
        val props = AppUrlProperties(
            clientBaseUrl = "http://localhost:3000",
            masterBaseUrl = "http://localhost:3000",
            adminBaseUrl = "http://localhost:3000",
        )
        assertDoesNotThrow { props.validate() }
    }

    @Test
    fun `validate passes with https in local profile`() {
        localProfile()
        val props = AppUrlProperties(
            clientBaseUrl = "https://qleex.com",
            masterBaseUrl = "https://master.qleex.com",
            adminBaseUrl = "https://admin.qleex.com",
        )
        assertDoesNotThrow { props.validate() }
    }

    // --- validate: prod profile ---

    @Test
    fun `validate passes with https in prod profile`() {
        prodProfile()
        val props = AppUrlProperties(
            clientBaseUrl = "https://qleex.com",
            masterBaseUrl = "https://master.qleex.com",
            adminBaseUrl = "https://admin.qleex.com",
        )
        assertDoesNotThrow { props.validate() }
    }

    @Test
    fun `validate fails without https in prod profile`() {
        prodProfile()
        val props = AppUrlProperties(
            clientBaseUrl = "http://qleex.com",
            masterBaseUrl = "https://master.qleex.com",
            adminBaseUrl = "https://admin.qleex.com",
        )
        val ex = assertThrows(IllegalArgumentException::class.java) { props.validate() }
        assertTrue(ex.message!!.contains("https://"))
    }

    @Test
    fun `validate fails with localhost in prod profile`() {
        prodProfile()
        val props = AppUrlProperties(
            clientBaseUrl = "https://localhost:3000",
            masterBaseUrl = "https://master.qleex.com",
            adminBaseUrl = "https://admin.qleex.com",
        )
        val ex = assertThrows(IllegalArgumentException::class.java) { props.validate() }
        assertTrue(ex.message!!.contains("localhost"))
    }

    // --- validate: general failures ---

    @Test
    fun `validate fails with spaces in URL`() {
        localProfile()
        val props = AppUrlProperties(clientBaseUrl = "http://local host:3000")
        val ex = assertThrows(IllegalArgumentException::class.java) { props.validate() }
        assertTrue(ex.message!!.contains("spaces"))
    }

    @Test
    fun `validate fails without http or https scheme`() {
        localProfile()
        val props = AppUrlProperties(clientBaseUrl = "ftp://example.com")
        val ex = assertThrows(IllegalArgumentException::class.java) { props.validate() }
        assertTrue(ex.message!!.contains("http://"))
    }

    // --- computed getters ---

    @Test
    fun `client getter trims whitespace and removes trailing slash`() {
        val props = AppUrlProperties(clientBaseUrl = "  https://qleex.com/  ")
        assertEquals("https://qleex.com", props.client)
    }

    @Test
    fun `master getter trims whitespace and removes trailing slash`() {
        val props = AppUrlProperties(masterBaseUrl = "https://master.qleex.com/ ")
        assertEquals("https://master.qleex.com", props.master)
    }

    @Test
    fun `admin getter trims whitespace and removes trailing slash`() {
        val props = AppUrlProperties(adminBaseUrl = " https://admin.qleex.com/ ")
        assertEquals("https://admin.qleex.com", props.admin)
    }

    // --- URL builders ---

    @Test
    fun `clientUrl concatenates path with leading slash`() {
        val props = AppUrlProperties(clientBaseUrl = "https://qleex.com")
        assertEquals("https://qleex.com/bookings/payment-return", props.clientUrl("/bookings/payment-return"))
    }

    @Test
    fun `clientUrl adds leading slash when missing`() {
        val props = AppUrlProperties(clientBaseUrl = "https://qleex.com")
        assertEquals("https://qleex.com/bookings", props.clientUrl("bookings"))
    }

    @Test
    fun `clientUrl with trailing slash base does not double slash`() {
        val props = AppUrlProperties(clientBaseUrl = "https://qleex.com/")
        assertEquals("https://qleex.com/bookings", props.clientUrl("/bookings"))
    }

    @Test
    fun `masterUrl builds correctly`() {
        val props = AppUrlProperties(masterBaseUrl = "https://master.qleex.com")
        assertEquals("https://master.qleex.com/dashboard", props.masterUrl("/dashboard"))
    }

    @Test
    fun `adminUrl builds correctly`() {
        val props = AppUrlProperties(adminBaseUrl = "https://admin.qleex.com")
        assertEquals("https://admin.qleex.com/users", props.adminUrl("/users"))
    }

    // --- test profile ---

    @Test
    fun `validate passes with http in test profile`() {
        System.setProperty("spring.profiles.active", "test")
        val props = AppUrlProperties(
            clientBaseUrl = "http://localhost:3000",
            masterBaseUrl = "http://localhost:3000",
            adminBaseUrl = "http://localhost:3000",
        )
        assertDoesNotThrow { props.validate() }
    }
}
