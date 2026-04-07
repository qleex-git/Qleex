package com.qleex.salons.dto

import java.util.UUID

enum class HealthLevel { HEALTHY, WARNING, CRITICAL }

data class SalonHealthDto(
    val salonId: UUID,
    val score: Int,
    val level: HealthLevel,
    val signals: List<String>,
)
