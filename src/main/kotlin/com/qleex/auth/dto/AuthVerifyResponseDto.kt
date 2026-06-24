package com.qleex.auth.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

/**
 * Discriminated response for all verify endpoints (phone-OTP, email-OTP,
 * telegram-init, telegram-deeplink, google-OAuth, apple-OAuth) AND
 * `/auth/registration/complete`.
 *
 * Two shapes on the wire (distinguished by the `result` field):
 *
 * **`result == "authenticated"`** (existing user OR new-user-with-bundled-regData):
 * ```json
 * { "result": "authenticated", "accessToken": "ey...", "refreshToken": "...",
 *   "tokenType": "Bearer", "newUser": false, "next": "home" }
 * ```
 *
 * **`result == "registration_pending"`** (new user, no `legalContext` in
 * request — default + only signup path since 2026-05-23):
 * ```json
 * { "result": "registration_pending",
 *   "pendingRegistration": { "pendingToken": "<43-char base64url>", "expiresInSeconds": 600 },
 *   "next": "consent" }
 * ```
 *
 * Design rationale (plan AD-1, AD-2):
 *  - **Discriminated by a `result` string field** (not by a `@JsonTypeInfo`
 *    polymorphic sealed hierarchy) — a flat data class with nullable branch-
 *    specific fields is sufficient and avoids the Jackson polymorphic-binding
 *    machinery that complicates client codegen. Clients inspect `result`
 *    manually and read either `accessToken` or `pendingRegistration`.
 *  - **Not an empty-string sentinel** for `accessToken`/`refreshToken`:
 *    legacy clients that gate auth on truthy `accessToken` would treat `""`
 *    as logged-in and poison their interceptor/cache. With `@JsonInclude(NON_NULL)`
 *    the unused branch's fields are simply absent from the wire — clean
 *    discriminated union.
 *  - **Server-driven `next`** hint (`"consent" | "name" | "home"`) — clients
 *    don't derive next-step state from "is pendingRegistration set"; the
 *    server tells them. Stripe-style.
 *  - **`@JsonInclude(NON_NULL)`** keeps the unused branch's fields absent from
 *    the wire — minimal surface for strict codegen on future mobile clients.
 *
 * Backwards compatibility: the [Companion.authenticated] form populates
 * `accessToken`/`refreshToken` at the top level, so a legacy frontend reading
 * `response.accessToken` continues to work seamlessly through the rollout.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AuthVerifyResponseDto(
    val result: String,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val tokenType: String? = null,
    @get:JsonProperty("newUser") val isNewUser: Boolean? = null,
    val pendingRegistration: PendingRegistrationDto? = null,
    /** "consent" | "name" | "home" — server-driven next-step hint. */
    val next: String? = null,
    /**
     * T2.4 — present only on a `registration_pending` response whose phone matches a master-created
     * off-platform record. Drives the "Вы [имя]?" plate; absent (NON_NULL) otherwise. The frontend
     * shows the claim step before consent and echoes the user's Yes/No as `claimStub` to /complete.
     */
    val claimableStub: ClaimableStubDto? = null,
) {
    companion object {
        const val RESULT_AUTHENTICATED = "authenticated"
        const val RESULT_REGISTRATION_PENDING = "registration_pending"

        const val NEXT_HOME = "home"
        const val NEXT_NAME = "name"
        const val NEXT_CONSENT = "consent"

        fun authenticated(tokens: TokenResponseDto, next: String): AuthVerifyResponseDto = AuthVerifyResponseDto(
            result = RESULT_AUTHENTICATED,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
            tokenType = tokens.tokenType,
            isNewUser = tokens.isNewUser,
            next = next,
        )

        fun pending(
            pendingToken: String,
            expiresInSeconds: Long,
            claimableStub: ClaimableStubDto? = null,
        ): AuthVerifyResponseDto = AuthVerifyResponseDto(
            result = RESULT_REGISTRATION_PENDING,
            pendingRegistration = PendingRegistrationDto(pendingToken, expiresInSeconds),
            next = NEXT_CONSENT,
            claimableStub = claimableStub,
        )
    }
}
