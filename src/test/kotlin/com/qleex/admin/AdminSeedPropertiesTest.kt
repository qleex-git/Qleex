package com.qleex.admin

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

class AdminSeedPropertiesTest {

    @Test
    fun `enabled=true, no phone, no email — fails validation`() {
        val props = AdminSeedProperties(enabled = true, phone = null, email = null)
        assertThrows<IllegalArgumentException> { props.validate() }
    }

    @Test
    fun `enabled=true, blank phone, blank email — fails validation`() {
        val props = AdminSeedProperties(enabled = true, phone = "  ", email = "")
        assertThrows<IllegalArgumentException> { props.validate() }
    }

    @Test
    fun `enabled=false — no validation`() {
        val props = AdminSeedProperties(enabled = false, phone = null, email = null)
        assertDoesNotThrow { props.validate() }
    }

    @Test
    fun `enabled=true, phone set — ok`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567", email = null)
        assertDoesNotThrow { props.validate() }
    }

    @Test
    fun `enabled=true, email set — ok`() {
        val props = AdminSeedProperties(enabled = true, phone = null, email = "admin@qleex.com")
        assertDoesNotThrow { props.validate() }
    }

    @Test
    fun `effectivePhone trims whitespace`() {
        val props = AdminSeedProperties(enabled = true, phone = "  +79991234567  ")
        assert(props.effectivePhone == "+79991234567")
    }

    @Test
    fun `effectiveEmail trims whitespace`() {
        val props = AdminSeedProperties(enabled = true, email = "  admin@qleex.com  ")
        assert(props.effectiveEmail == "admin@qleex.com")
    }

    @Test
    fun `effectivePhone returns null for blank`() {
        val props = AdminSeedProperties(enabled = true, phone = "  ", email = "admin@qleex.com")
        assert(props.effectivePhone == null)
    }
}
