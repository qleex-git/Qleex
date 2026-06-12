package com.qleex.analytics.query

import com.qleex.analytics.dto.TrustSafetyDto
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Read-only trust & safety snapshot (counts only — no per-individual rows). Reuses the same
 * native-aggregate style as HealthFactCollector.
 */
@Component
class TrustSafetyQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getSnapshot(): TrustSafetyDto = TrustSafetyDto(
        trustedDevices = queryLong("SELECT COUNT(*) FROM trusted_devices WHERE trust_status = 'TRUSTED'"),
        revokedDevices = queryLong("SELECT COUNT(*) FROM trusted_devices WHERE trust_status = 'REVOKED'"),
        highRiskDevices = queryLong("SELECT COUNT(*) FROM trusted_devices WHERE risk_score >= 50"),
        // OTP rows that exhausted their attempt budget = brute-force / abuse signal.
        otpBruteForceSignals = queryLong("SELECT COUNT(*) FROM otp_codes WHERE attempts >= max_attempts"),
        pendingDeletion = queryLong("SELECT COUNT(*) FROM users WHERE status = 'PENDING_DELETION'"),
        deletedLast30d = queryLong(
            "SELECT COUNT(*) FROM users WHERE status = 'DELETED' AND deletion_finalized_at >= NOW() - INTERVAL '30 days'",
        ),
        legalWithdrawals = queryLong("SELECT COUNT(*) FROM user_legal_acceptances WHERE withdrawn_at IS NOT NULL"),
    )
}
