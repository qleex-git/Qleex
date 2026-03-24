package com.qleex.consent.dto

import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision

data class UpdateConsentDto(
    val functional: ConsentDecision? = null,
    val analytics: ConsentDecision? = null,
    val analyticsMode: AnalyticsConsentMode? = null,
    val marketing: ConsentDecision? = null,
)
