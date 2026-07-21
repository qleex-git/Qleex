package com.qleex.masters.dto

data class CityDto(
    val id: String,
    val name: String,
    /**
     * [name] in the Russian prepositional case — the form that goes after «в»
     * («в Москве»). Served so every client (web, mobile, email) gets
     * grammatical copy from one place instead of inventing its own declension
     * table. Falls back to [name] for an unmapped city.
     */
    val namePrepositional: String,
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
