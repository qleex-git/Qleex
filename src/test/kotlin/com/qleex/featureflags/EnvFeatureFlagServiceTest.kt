package com.qleex.featureflags

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment

class EnvFeatureFlagServiceTest {

    @Test
    fun `namespaced key wins over legacy and default`() {
        val env = MockEnvironment()
            .withProperty("app.feature-flags.payments.enabled", "true")
            .withProperty("app.payments.enabled", "false")
        val service = EnvFeatureFlagService(env)

        assertTrue(service.isEnabled("payments.enabled", default = false))
    }

    @Test
    fun `legacy key wins over default when namespaced absent`() {
        val env = MockEnvironment().withProperty("app.payments.enabled", "true")
        val service = EnvFeatureFlagService(env)

        assertTrue(service.isEnabled("payments.enabled", default = false))
    }

    @Test
    fun `default returns when no key present`() {
        val service = EnvFeatureFlagService(MockEnvironment())

        assertFalse(service.isEnabled("unknown.flag", default = false))
        assertTrue(service.isEnabled("unknown.flag", default = true))
    }

    @Test
    fun `variant resolves namespaced then legacy then default`() {
        val ns = MockEnvironment().withProperty("app.feature-flags.bucket", "A")
        assertEquals("A", EnvFeatureFlagService(ns).variant("bucket", "Z"))

        val legacy = MockEnvironment().withProperty("app.bucket", "B")
        assertEquals("B", EnvFeatureFlagService(legacy).variant("bucket", "Z"))

        assertEquals("Z", EnvFeatureFlagService(MockEnvironment()).variant("bucket", "Z"))
    }

    @Test
    fun `boolean parsing tolerates capitalized values`() {
        val env = MockEnvironment().withProperty("app.feature-flags.x", "TRUE")
        assertTrue(EnvFeatureFlagService(env).isEnabled("x", default = false))
    }
}
