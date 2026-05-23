package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * Body of `POST /api/v1/auth/registration/complete` — finalises a pending
 * registration issued by a prior verify call.
 *
 * `marketingOptIn` is captured **in the body** (not as a separate
 * fire-and-forget POST) so the marketing consent decision lands in the same
 * database transaction as user creation. Failure of either rolls the whole
 * flow back — no drift between auth state and consent state. Plan AD-8.
 */
data class RegistrationCompleteDto(
    @field:NotBlank
    @field:Size(min = 32, max = 128)
    val pendingToken: String,

    val deviceId: String? = null,

    @field:Valid
    val registrationData: RegistrationDataDto,

    /** Optional opt-in for marketing emails. Default false (38-ФЗ default-no). */
    val marketingOptIn: Boolean = false,
)
