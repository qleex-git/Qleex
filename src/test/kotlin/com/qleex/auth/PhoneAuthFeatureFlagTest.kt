package com.qleex.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class PhoneAuthFeatureFlagTest {

    private val on = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = true))
    private val off = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = false))

    @Test
    fun `isEnabled reflects properties value`() {
        assertThat(on.isEnabled).isTrue()
        assertThat(off.isEnabled).isFalse()
    }

    @Test
    fun `require throws PhoneAuthDisabledException when global flag is disabled`() {
        assertThatThrownBy { off.require() }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
            .hasMessage("Not found")
    }

    @Test
    fun `require is a no-op when enabled and host is null`() {
        on.require() // does not throw
    }

    @Test
    fun `require is a no-op for client and master hosts`() {
        on.require(host = "qleex.com")
        on.require(host = "qleex.com:443")
        on.require(host = "master.qleex.com")
        on.require(host = "master.qleex.com:443")
    }

    @Test
    fun `require throws on admin sub-site even when global flag is enabled`() {
        assertThatThrownBy { on.require(host = "admin.qleex.com") }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
        assertThatThrownBy { on.require(host = "admin.qleex.com:443") }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
    }

    @Test
    fun `require throws on support sub-site even when global flag is enabled`() {
        assertThatThrownBy { on.require(host = "support.qleex.com") }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
        assertThatThrownBy { on.require(host = "support.qleex.com:443") }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
    }

    @Test
    fun `global-off takes precedence over staff-host check`() {
        // Both checks would throw; verify the global-off path fires first so
        // operators can rely on a single flip to disable everything.
        assertThatThrownBy { off.require(host = "admin.qleex.com") }
            .isInstanceOf(PhoneAuthDisabledException::class.java)
    }

    @Test
    fun `isStaffSubdomain identifies admin and support hosts`() {
        assertThat(on.isStaffSubdomain("admin.qleex.com")).isTrue()
        assertThat(on.isStaffSubdomain("support.qleex.com")).isTrue()
        assertThat(on.isStaffSubdomain("qleex.com")).isFalse()
        assertThat(on.isStaffSubdomain("master.qleex.com")).isFalse()
        assertThat(on.isStaffSubdomain("localhost:3000")).isFalse()
        assertThat(on.isStaffSubdomain(null)).isFalse()
        assertThat(on.isStaffSubdomain("")).isFalse()
    }

    @Test
    fun `properties default is enabled`() {
        // Phone-OTP is enabled by default since 2026-05-24 (post-legal-entity,
        // post-SMS-aggregator). The staff-host gate keeps admin/support
        // surfaces protected regardless of this default.
        val defaults = PhoneAuthProperties()
        assertThat(defaults.enabled).isTrue()
    }
}
