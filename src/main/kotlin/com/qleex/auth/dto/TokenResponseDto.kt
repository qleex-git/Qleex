package com.qleex.auth.dto

import com.fasterxml.jackson.annotation.JsonProperty

data class TokenResponseDto(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String = "Bearer",
    @get:JsonProperty("newUser") val isNewUser: Boolean = false,
)
