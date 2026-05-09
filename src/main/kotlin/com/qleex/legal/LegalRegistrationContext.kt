package com.qleex.legal

import com.qleex.users.enums.Gender
import jakarta.servlet.http.HttpServletRequest
import java.time.LocalDate
import java.util.UUID

/**
 * Bundle of legal-acceptance + demographics fields collected by the
 * frontend at registration and forwarded through the auth flow to
 * `AuthService.findOrCreateUserWithLegalGate`.
 *
 * The presence of this context on a verify/login call is the signal
 * that "I am ready to register this user if they don't already exist".
 * For a returning user (existing identity row) the context is ignored;
 * for a new user it gates creation through `LegalGateService` and
 * records acceptances via `LegalDocumentService`.
 *
 * Frontend always supplies all fields; backend accepts and validates
 * only on the user-creation branch. That keeps DTOs uniform across
 * the 6 first-time-create endpoints (phone-verify, email-verify,
 * telegram, telegram-verify, google, apple).
 */
data class LegalRegistrationContext(
    val acceptedDocumentIds: List<UUID>,
    val ageDeclared: Boolean,
    val gender: Gender? = null,
    val birthDate: LocalDate? = null,
    val request: HttpServletRequest? = null,
    val locale: String = "ru",
)
