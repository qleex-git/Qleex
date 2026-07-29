package com.qleex.admin.dto

import com.qleex.common.json.NormalizedEmailDeserializer
import com.qleex.users.enums.Role
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import tools.jackson.databind.annotation.JsonDeserialize

/** Request to invite a new staff member (ADMIN or SUPPORT). */
data class CreateStaffDto(
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val email: String,

    @field:NotBlank
    @field:Size(max = 120)
    val name: String,

    val role: Role,
)
