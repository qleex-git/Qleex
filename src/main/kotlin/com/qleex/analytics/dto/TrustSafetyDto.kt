package com.qleex.analytics.dto

/** Read-only trust & safety operational snapshot (no PII rows — counts only). */
data class TrustSafetyDto(
    val trustedDevices: Long,
    val revokedDevices: Long,
    val highRiskDevices: Long,
    val otpBruteForceSignals: Long,
    val pendingDeletion: Long,
    val deletedLast30d: Long,
    val legalWithdrawals: Long,
)
