package com.qleex.reviews.dto

import com.qleex.common.exception.BusinessRuleException
import jakarta.validation.constraints.Size

data class CreateReviewReplyDto(
    @field:Size(max = 500)
    val text: String? = null,
) {
    val effectiveText: String get() {
        val trimmed = text?.trim()?.replace(Regex("\\s+"), " ")
        if (trimmed.isNullOrEmpty()) throw BusinessRuleException("Reply text is required")
        return trimmed
    }
}
