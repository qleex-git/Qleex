package com.qleex.admin.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Request to change a staff member's email (re-invites to the new address). */
data class ChangeStaffEmailDto(
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    val email: String,
)
