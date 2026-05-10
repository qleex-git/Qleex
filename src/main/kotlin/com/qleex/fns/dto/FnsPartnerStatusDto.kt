package com.qleex.fns.dto

import com.qleex.fns.FnsBindStatus
import java.time.Instant

/**
 * Response of `GET /api/v1/app/masters/me/fns/status`.
 *
 * Populates the master dashboard «Мой налог» card.
 */
data class FnsPartnerStatusDto(
    val status: FnsBindStatus,
    val boundAt: Instant?,
    val revokedAt: Instant?,
    val grantedPermissions: List<String>,
    val lastVerifiedAt: Instant?,
    val bindIntentAt: Instant?,
    /**
     * True when the platform's FNS partner certificate is configured. False
     * means we're in stub mode — bind intent is recorded for UI testing but
     * doesn't reach ФНС.
     */
    val partnerCertConfigured: Boolean,
)
