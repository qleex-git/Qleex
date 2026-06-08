package com.qleex.auth

/**
 * Thrown by [RefreshTokenService.refresh] when a just-rotated refresh token is
 * replayed by the SAME device within the reuse-leeway grace window — a benign
 * client race (concurrent tabs / network retry / cookie-rotation lag), NOT a
 * stolen-token replay.
 *
 * Deliberately a plain [RuntimeException] (NOT a [org.springframework.security.authentication.BadCredentialsException])
 * so [com.qleex.common.exception.GlobalExceptionHandler] maps it to a DISTINCT
 * 409 + `REFRESH_GRACE_RETRY` response, separate from the 401 that every terminal
 * auth failure returns. This lets the Next.js BFF tell a transient rotation race
 * apart from a dead session and AVOID deleting the (already-rotated) `qleex_rt`
 * cookie — without that signal the BFF wiped the fresh cookie and the client's
 * retry-once recovery (auth-session.ts `doRefreshFetch`) had nothing to send.
 *
 * See ADR 0013 (refresh-reuse-leeway) + `RefreshTokenReuseService`.
 */
class RefreshGraceConflictException(
    message: String = "Refresh token rotation race — retry with the rotated token",
) : RuntimeException(message)
