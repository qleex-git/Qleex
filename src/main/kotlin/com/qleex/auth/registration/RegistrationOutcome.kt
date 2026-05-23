package com.qleex.auth.registration

import com.qleex.users.entity.User

/**
 * Result of `AuthService.findOrCreateUserOrPending` — non-throwing variant of
 * `findOrCreateUserWithLegalGate`. Verify endpoints branch exhaustively on this
 * and either return real tokens or a pending-token response per
 * [com.qleex.auth.dto.AuthVerifyResponseDto].
 *
 * See ~/.claude/plans/crystalline-enchanting-eich.md Rev 2 AD-1 / AD-3.
 */
sealed interface RegistrationOutcome {

    /** Existing identity row found — return tokens immediately. */
    data class Existing(val user: User) : RegistrationOutcome

    /**
     * No identity row, but request carried a complete `LegalRegistrationContext`
     * — user created via legacy strict path (`findOrCreateUserWithLegalGate`).
     */
    data class NewCreated(val user: User) : RegistrationOutcome

    /**
     * No identity row AND no `legalContext` in request — opaque single-use
     * pending token issued; client must POST it back to
     * `/auth/registration/complete` with the full legal acceptance bundle
     * within [expiresInSeconds] to finalise the account.
     *
     * [rawToken] is the only place the unhashed token exists; it is never
     * persisted server-side (only the SHA-256 in [RegistrationPendingToken.tokenHash]).
     */
    data class NewPending(val rawToken: String, val expiresInSeconds: Long) : RegistrationOutcome
}
