package com.qleex.masters.dto

data class SlugCheckDto(
    val available: Boolean,
    val suggestion: String? = null,
    val normalized: String? = null,
)
