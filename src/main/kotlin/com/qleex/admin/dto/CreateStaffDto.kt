package com.qleex.admin.dto

import com.qleex.users.enums.Role
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Request to invite a new staff member (ADMIN or SUPPORT). */
data class CreateStaffDto(
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    val email: String,

    @field:NotBlank
    @field:Size(max = 120)
    val name: String,

    val role: Role,
)
