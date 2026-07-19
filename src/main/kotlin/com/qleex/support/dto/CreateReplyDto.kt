package com.qleex.support.dto

import com.fasterxml.jackson.annotation.JsonIgnore
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class CreateReplyDto(
    @field:NotBlank @field:Size(max = 5000) val message: String,
    val isInternal: Boolean? = null,
) {
    // Derived, not part of the wire contract. Without this it is introspected as a REQUIRED property of
    // the request schema, so generated clients demand a field the server ignores on the way in.
    @get:JsonIgnore
    val effectiveIsInternal: Boolean get() = isInternal ?: false
}
