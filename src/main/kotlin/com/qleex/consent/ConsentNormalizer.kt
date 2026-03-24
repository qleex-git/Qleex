package com.qleex.consent

import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision
import com.qleex.consent.enums.ConsentPreset

object ConsentNormalizer {

    /**
     * Canonical normalization. Backend is authoritative.
     *
     * Rules:
     *  R1. analytics != GRANTED  ⇒  analyticsMode = OFF
     *  R2. analytics == GRANTED && analyticsMode == null  ⇒  analyticsMode = OFF (internal safety)
     *  R3. ESSENTIAL is implicit — never stored as mutable field
     *  R4. Presets centralized here, version-aware
     */
    fun normalize(
        functional: ConsentDecision,
        analytics: ConsentDecision,
        analyticsMode: AnalyticsConsentMode?,
        marketing: ConsentDecision,
    ): NormalizedConsent {
        val effectiveMode = when {
            analytics != ConsentDecision.GRANTED -> AnalyticsConsentMode.OFF
            analyticsMode == null -> AnalyticsConsentMode.OFF
            else -> analyticsMode
        }
        return NormalizedConsent(functional, analytics, effectiveMode, marketing)
    }

    fun fromPreset(preset: ConsentPreset): NormalizedConsent = when (preset) {
        ConsentPreset.ACCEPT_ALL -> NormalizedConsent(
            ConsentDecision.GRANTED, ConsentDecision.GRANTED,
            AnalyticsConsentMode.FULL, ConsentDecision.GRANTED,
        )
        ConsentPreset.REJECT_NON_ESSENTIAL -> NormalizedConsent(
            ConsentDecision.DENIED, ConsentDecision.DENIED,
            AnalyticsConsentMode.OFF, ConsentDecision.DENIED,
        )
        ConsentPreset.REDUCED_STATS_ONLY -> NormalizedConsent(
            ConsentDecision.DENIED, ConsentDecision.GRANTED,
            AnalyticsConsentMode.REDUCED, ConsentDecision.DENIED,
        )
    }
}
