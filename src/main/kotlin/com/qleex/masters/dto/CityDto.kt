package com.qleex.masters.dto

data class CityDto(
    val id: String,
    val name: String,
    val slug: String,
    val timezone: String,
    val region: String? = null,
    val isPopular: Boolean = false,
    val activeMasterCount: Long = 0,
    val availability: CityAvailability = CityAvailability.SUPPORTED_NO_SUPPLY,
)

enum class CityAvailability {
    SUPPORTED_WITH_SUPPLY,
    SUPPORTED_NO_SUPPLY,
}
