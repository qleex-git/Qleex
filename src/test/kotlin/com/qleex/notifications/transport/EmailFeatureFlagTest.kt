package com.qleex.notifications.transport

import com.qleex.common.outbox.DomainEventType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `EmailFeatureFlag` is the staged-rollout gate for the Postbox transport. The contract is
 * tiny but mistakes here have an outsized effect — a typo in the env list silently blocks an
 * entire email category from production. These tests pin the contract: case-insensitivity,
 * whitespace tolerance, and the `ALL` umbrella.
 */
class EmailFeatureFlagTest {

    @Test
    fun `empty list blocks every category`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = emptyList() }
        assertFalse(flag.isEnabled("OTP"))
        assertFalse(flag.isEnabled(DomainEventType.BOOKING_CONFIRMED))
        assertFalse(flag.isEnabledFor(EmailFeatureFlag.SyntheticEmailCategory.OTP))
    }

    @Test
    fun `explicit category in list opens just that one`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = listOf("OTP", "BOOKING_CONFIRMED") }
        assertTrue(flag.isEnabled("OTP"))
        assertTrue(flag.isEnabled(DomainEventType.BOOKING_CONFIRMED))
        assertFalse(flag.isEnabled(DomainEventType.BOOKING_CANCELLED))
        assertFalse(flag.isEnabled(DomainEventType.REMINDER_24H))
    }

    @Test
    fun `ALL umbrella opens every category`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = listOf("ALL") }
        assertTrue(flag.isEnabled("OTP"))
        assertTrue(flag.isEnabled(DomainEventType.BOOKING_CONFIRMED))
        assertTrue(flag.isEnabled(DomainEventType.REMINDER_1H))
        assertTrue(flag.isEnabled(DomainEventType.REVIEW_CREATED))
        assertTrue(flag.isEnabledFor(EmailFeatureFlag.SyntheticEmailCategory.PAYMENT_RECEIPT))
    }

    @Test
    fun `category match is case-insensitive`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = listOf("otp", "booking_confirmed") }
        assertTrue(flag.isEnabled("OTP"))
        assertTrue(flag.isEnabled("Otp"))
        assertTrue(flag.isEnabled(DomainEventType.BOOKING_CONFIRMED))
    }

    @Test
    fun `whitespace around category names is trimmed`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = listOf("  OTP  ", "\tBOOKING_CONFIRMED\n") }
        assertTrue(flag.isEnabled("OTP"))
        assertTrue(flag.isEnabled("BOOKING_CONFIRMED"))
    }

    @Test
    fun `synthetic categories cover the OTP magic-link security receipt aftercare set`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = listOf("ALL") }
        for (cat in EmailFeatureFlag.SyntheticEmailCategory.values()) {
            assertTrue(flag.isEnabledFor(cat), "ALL should cover synthetic category $cat")
        }
    }

    @Test
    fun `unknown category is rejected — defends against env typos`() {
        val flag = EmailFeatureFlag().apply { enabledCategories = listOf("BOOKKING_CONFIRMED") } // typo
        assertFalse(flag.isEnabled("BOOKING_CONFIRMED"), "typo'd env value should not match the real category")
    }
}
