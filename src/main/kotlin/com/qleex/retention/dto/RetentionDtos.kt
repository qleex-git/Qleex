package com.qleex.retention.dto

/** Master win-back dashboard summary. Money in RUBLES (kopecks ÷100). */
data class RetentionSummaryDto(
    val periodDays: Int,
    val recoveredRubles: Long,
    val recoveredCount: Long,
    val sentCount: Long,
    val atRiskCount: Long,
)

/** Result of a master-triggered manual win-back send. */
data class RemindResultDto(
    val sent: Int,
    val skipped: Int,
    /** Skip reason (EligibilityResult name) → count, so the master sees WHY some weren't sent. */
    val skipReasons: Map<String, Int>,
)
