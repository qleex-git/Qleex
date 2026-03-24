package com.qleex.masters.dto

data class CityDto(
    val id: String,
    val name: String,
    val slug: String,
    val timezone: String,
    val region: String? = null,
    val isPopular: Boolean = false,
)
