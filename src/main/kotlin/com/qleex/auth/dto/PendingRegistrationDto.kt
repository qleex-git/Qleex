package com.qleex.auth.dto

/**
 * Pending-registration handoff returned by verify endpoints in the two-stage
 * signup flow (default + only signup path since 2026-05-23). The client
 * POSTs [pendingToken] back to `/auth/registration/complete` with the legal
 * acceptance bundle within [expiresInSeconds] to finalise the account.
 *
 * `expiresInSeconds` (not `expiresAt: Instant`) — skew-immune; client can
 * render a countdown without server-clock sync.
 *
 * No `provider` field — the client already knows which provider it used.
 * Smaller wire surface = smaller attack surface.
 */
data class PendingRegistrationDto(
    val pendingToken: String,
    val expiresInSeconds: Long,
)
