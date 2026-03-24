package com.qleex.consent

import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision

data class NormalizedConsent(
    val functional: ConsentDecision,
    val analytics: ConsentDecision,
    val analyticsMode: AnalyticsConsentMode,
    val marketing: ConsentDecision,
)
