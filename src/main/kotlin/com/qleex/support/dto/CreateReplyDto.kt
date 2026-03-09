package com.qleex.support.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class CreateReplyDto(
    @field:NotBlank @field:Size(max = 5000) val message: String,
    val isInternal: Boolean? = null,
) {
    val effectiveIsInternal: Boolean get() = isInternal ?: false
}
