package com.qleex.users.dto

import com.qleex.common.validation.ValidPublicUrl
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class UpdateUserDto(
    @field:NotBlank
    val name: String,

    @field:ValidPublicUrl
    @field:Size(max = 2048)
    val avatarUrl: String? = null,
)
