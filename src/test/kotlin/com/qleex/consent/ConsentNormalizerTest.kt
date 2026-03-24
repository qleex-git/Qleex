package com.qleex.consent

import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision
import com.qleex.consent.enums.ConsentPreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ConsentNormalizerTest {

    @Test
    fun `analytics DENIED forces analyticsMode to OFF`() {
        val result = ConsentNormalizer.normalize(
            ConsentDecision.GRANTED, ConsentDecision.DENIED, AnalyticsConsentMode.FULL, ConsentDecision.GRANTED,
        )
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
    }

    @Test
    fun `analytics UNDECIDED forces analyticsMode to OFF`() {
        val result = ConsentNormalizer.normalize(
            ConsentDecision.GRANTED, ConsentDecision.UNDECIDED, AnalyticsConsentMode.REDUCED, ConsentDecision.GRANTED,
        )
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
    }

    @Test
    fun `analytics GRANTED preserves REDUCED mode`() {
        val result = ConsentNormalizer.normalize(
            ConsentDecision.GRANTED, ConsentDecision.GRANTED, AnalyticsConsentMode.REDUCED, ConsentDecision.DENIED,
        )
        assertEquals(AnalyticsConsentMode.REDUCED, result.analyticsMode)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
    }

    @Test
    fun `analytics GRANTED with null mode defaults to OFF`() {
        val result = ConsentNormalizer.normalize(
            ConsentDecision.GRANTED, ConsentDecision.GRANTED, null, ConsentDecision.GRANTED,
        )
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
    }

    @Test
    fun `fromPreset ACCEPT_ALL sets all GRANTED with FULL mode`() {
        val result = ConsentNormalizer.fromPreset(ConsentPreset.ACCEPT_ALL)
        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
        assertEquals(AnalyticsConsentMode.FULL, result.analyticsMode)
        assertEquals(ConsentDecision.GRANTED, result.marketing)
    }

    @Test
    fun `fromPreset REJECT_NON_ESSENTIAL sets all DENIED with OFF mode`() {
        val result = ConsentNormalizer.fromPreset(ConsentPreset.REJECT_NON_ESSENTIAL)
        assertEquals(ConsentDecision.DENIED, result.functional)
        assertEquals(ConsentDecision.DENIED, result.analytics)
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
        assertEquals(ConsentDecision.DENIED, result.marketing)
    }

    @Test
    fun `fromPreset REDUCED_STATS_ONLY grants analytics with REDUCED mode`() {
        val result = ConsentNormalizer.fromPreset(ConsentPreset.REDUCED_STATS_ONLY)
        assertEquals(ConsentDecision.DENIED, result.functional)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
        assertEquals(AnalyticsConsentMode.REDUCED, result.analyticsMode)
        assertEquals(ConsentDecision.DENIED, result.marketing)
    }

    @Test
    fun `NormalizedConsent data class equality`() {
        val a = NormalizedConsent(ConsentDecision.GRANTED, ConsentDecision.GRANTED, AnalyticsConsentMode.FULL, ConsentDecision.DENIED)
        val b = NormalizedConsent(ConsentDecision.GRANTED, ConsentDecision.GRANTED, AnalyticsConsentMode.FULL, ConsentDecision.DENIED)
        assertEquals(a, b)
    }
}
