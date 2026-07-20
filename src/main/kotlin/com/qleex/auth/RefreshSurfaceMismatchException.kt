package com.qleex.auth

/**
 * Thrown by [RefreshTokenService.refresh] when the request surface differs from the
 * surface the presented refresh token was minted for (e.g. a CLIENT-minted RT
 * presented on `master.qleex.com`).
 *
 * This is NOT a dead session. The RT is deliberately left in place — it remains
 * valid on its own surface — so the failure must not be reported as a terminal auth
 * error. Deliberately a plain [RuntimeException] (NOT a
 * [org.springframework.security.authentication.BadCredentialsException]) so
 * [com.qleex.common.exception.GlobalExceptionHandler] maps it to a DISTINCT 409 +
 * [com.qleex.common.response.ErrorCode.REFRESH_SURFACE_MISMATCH].
 *
 * Why the distinction is load-bearing (2026-07 reload-logout root cause): the BFF
 * classified every non-5xx, non-grace failure as terminal and DELETED `qleex_rt`,
 * including the legacy `.qleex.com`-shared scope. A user whose shared cookie held a
 * CLIENT-surface RT therefore lost the session on EVERY surface the moment they
 * loaded master/admin — 16 such events across 4 users in prod audit over three days,
 * recurring up to five times a day for a single user. The backend already avoided
 * deleting the RT here; that intent was being undone downstream.
 */
class RefreshSurfaceMismatchException(
    message: String = "Refresh token belongs to a different surface",
) : RuntimeException(message)
