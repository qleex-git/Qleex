package com.qleex.users.dto

import com.qleex.common.validation.ValidPublicUrl
import com.qleex.users.enums.Gender
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.LocalDate

/**
 * Profile update payload. `gender` and `birthDate` are demographics added in V39 — both
 * optional. `birthDate` is post-registration-editable: validation in `WhoamiController.updateMe`
 * enforces ≥14 years to absorb obvious typos. The legally-binding 18+ self-declaration is the
 * `users.age_declared_at` field which is IMMUTABLE post-set (set at registration via
 * `LegalGateService.assertAcceptanceComplete`).
 */
data class UpdateUserDto(
    @field:NotBlank
    val name: String,

    @field:ValidPublicUrl
    @field:Size(max = 2048)
    val avatarUrl: String? = null,

    /**
     * Self-declared gender. `null` leaves the existing value untouched (so the same DTO can
     * be POSTed without explicitly clearing the field). `NOT_SPECIFIED` explicitly clears.
     */
    val gender: Gender? = null,

    /**
     * Self-declared date of birth. `null` leaves untouched. Validated server-side as
     * ≥14 years before today (typo guard — the binding 18+ declaration lives elsewhere).
     */
    val birthDate: LocalDate? = null,
)
