package com.qleex.storage.dto

data class PresignedUrlResponseDto(
    val uploadUrl: String,
    val publicUrl: String,
    val key: String,
)
