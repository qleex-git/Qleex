package com.qleex.retention.dto

import com.qleex.retention.enums.EligibilityResult
import java.time.LocalDate

data class EligibilityEvaluation(
    val result: EligibilityResult,
    val overdueDays: Int = 0,
    val predictedNextVisit: LocalDate? = null,
)
