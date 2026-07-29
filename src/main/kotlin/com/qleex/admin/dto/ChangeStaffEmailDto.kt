package com.qleex.admin.dto

import com.qleex.common.json.NormalizedEmailDeserializer
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import tools.jackson.databind.annotation.JsonDeserialize

/** Request to change a staff member's email (re-invites to the new address). */
data class ChangeStaffEmailDto(
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val email: String,
)
