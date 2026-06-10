package com.qleex.admin.dto

import jakarta.validation.constraints.Size

/** Admin action on a master address in the verification queue. */
enum class VerifyAddressAction {
    /** Address is fine as-is → mark VERIFIED. */
    APPROVE,

    /** Address is wrong → keep flagged (reason audited; master follow-up handled out-of-band). */
    REJECT,

    /** Correct the address to the nearest geocoder match — fills coordinates, sets VERIFIED. */
    SNAP,
}

/**
 * Body for `PATCH /api/v1/admin/masters/{id}/address/verify`. Mirrors the
 * [ModeratePortfolioDto] shape (action + mandatory reason). For `SNAP`, the
 * corrected coordinates are required and the address/shortAddress are optional
 * overrides taken from the chosen geocoder suggestion.
 */
data class VerifyAddressDto(
    val action: VerifyAddressAction,
    @field:Size(min = 5, max = 500, message = "Причина должна быть от 5 до 500 символов")
    val reason: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    @field:Size(max = 500)
    val address: String? = null,
    @field:Size(max = 200)
    val shortAddress: String? = null,
)
