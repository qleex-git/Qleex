package com.qleex.consent.dto

import com.qleex.consent.entity.ConsentPreferences
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision
import java.time.Instant

data class ConsentPreferencesDto(
    val functional: ConsentDecision,
    val analytics: ConsentDecision,
    val analyticsMode: AnalyticsConsentMode,
    val marketing: ConsentDecision,
    val consentVersion: Int,
    val currentPolicyVersion: Int,
    val isOutdated: Boolean,
    val updatedAt: Instant,
) {
    companion object {
        fun from(entity: ConsentPreferences, policyVersion: Int) = ConsentPreferencesDto(
            functional = entity.functional,
            analytics = entity.analytics,
            analyticsMode = entity.analyticsMode,
            marketing = entity.marketing,
            consentVersion = entity.consentVersion,
            currentPolicyVersion = policyVersion,
            isOutdated = entity.consentVersion < policyVersion,
            updatedAt = entity.updatedAt,
        )

        fun undecided(policyVersion: Int) = ConsentPreferencesDto(
            functional = ConsentDecision.UNDECIDED,
            analytics = ConsentDecision.UNDECIDED,
            analyticsMode = AnalyticsConsentMode.OFF,
            marketing = ConsentDecision.UNDECIDED,
            consentVersion = 0,
            currentPolicyVersion = policyVersion,
            isOutdated = true,
            updatedAt = Instant.now(),
        )
    }
}
