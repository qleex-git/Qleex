package com.qleex.auth.dto

import com.qleex.users.enums.Gender
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.util.UUID

/**
 * Optional bundle of legal-acceptance + demographics fields supplied by
 * the frontend at registration. Embedded in every first-time-create
 * verify/login DTO (PhoneOtpVerify / EmailOtpVerify / TelegramAuth /
 * TelegramLoginVerify / OAuthLogin).
 *
 * For a returning user (existing identity) the backend ignores this
 * bundle. For a brand-new user creation, `AuthService.findOrCreateUserWithLegalGate`
 * forwards it to `LegalGateService.assertAcceptanceComplete` and then
 * to `LegalDocumentService.recordAcceptance` — wired together as the
 * single guarded path for first-time-create (Guardrail 1).
 *
 * Frontend always supplies all fields when the user has just submitted
 * the registration form. Backend uses them ONLY on the new-user branch
 * to avoid re-recording acceptances on every login.
 */
data class RegistrationDataDto(
    @field:Size(max = 16, message = "no more than 16 acceptances accepted in one call")
    val acceptances: List<UUID>? = null,
    val ageDeclared: Boolean? = null,
    val gender: Gender? = null,
    val birthDate: LocalDate? = null,
)
