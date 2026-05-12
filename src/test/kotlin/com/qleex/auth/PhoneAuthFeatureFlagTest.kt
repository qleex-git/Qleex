package com.qleex.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class PhoneAuthFeatureFlagTest {

    @Test
    fun `isEnabled reflects properties value`() {
        val on = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = true))
        val off = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = false))

        assertThat(on.isEnabled).isTrue()
        assertThat(off.isEnabled).isFalse()
    }

    @Test
    fun `require throws PhoneAuthDisabledException when disabled`() {
        val off = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = false))

        assertThatThrownBy { off.require() }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
            .hasMessage("Not found")
    }

    @Test
    fun `require is a no-op when enabled`() {
        val on = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = true))

        on.require() // does not throw
    }

    @Test
    fun `properties default is disabled`() {
        // Defense-in-depth: if `application.yml` ever loses the line that pins
        // app.auth.phone.enabled to ${PHONE_AUTH_ENABLED:false}, this still
        // returns false. Phone-auth must never accidentally turn ON.
        val defaults = PhoneAuthProperties()

        assertThat(defaults.enabled).isFalse()
    }
}
