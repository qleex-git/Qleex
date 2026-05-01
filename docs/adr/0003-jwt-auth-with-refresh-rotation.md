# 0003. JWT access tokens + DB-stored refresh rotation

Date: 2026-03-25
Status: Accepted

## Context

Auth has to work for Telegram Mini App, Web, future Android/iOS, and Admin.
Sessions in cookies + sticky LB would couple us to a deployment topology;
stateless JWT lets every client (web cookie + native header) speak the same
protocol.

The classic JWT problem is revocation. Three options were on the table:

- Pure JWT, no revocation — terrible for "logout everywhere", account
  deletion, password reset.
- Long-lived JWT with allow-list / deny-list in Redis — works but couples
  every request to a Redis hop.
- Short-lived access token + DB-stored refresh token — refresh rotation gives
  us revocation without per-request DB hits.

## Decision

- **Access token**: JWT, 15 min lifetime, signed with HS256. Carries `role`
  claim. Verified locally on every request — no DB hit on the hot path.
- **Refresh token**: opaque random UUID, stored as SHA-256 hash in
  `refresh_tokens` table, 30-day lifetime, single-use (rotation on each
  refresh). Issuing a new RT invalidates the prior one in the same row
  (`replaced_by_id`).
- **Dual-key signing** (W3.1, `a2cf167`): primary issues, primary+secondary
  verify. Lets us rotate the JWT secret without invalidating active sessions
  during the 30-day RT grace window.
- **Token blocklist** (W2): a per-user "not-before" timestamp in Redis. Logout
  bumps the user's `iat` cutoff; access tokens issued before it are rejected
  on the next request without round-tripping the auth DB. Fail-open on Redis
  outage (the next refresh would catch a revoked session anyway).

## Consequences

**Easier:**
- Stateless on the access-token path — every API request is verified by
  signature math.
- "Logout everywhere" = bump the user's `iat` cutoff in Redis once.
- Compromised JWT secret recovery = rotate primary, leave old as secondary
  for 30 days, deploy. No sign-out of all users.

**Harder:**
- Two storage layers (JWT signature + DB row) — every refresh writes a row.
  At our scale (≤1k refreshes/min) this is fine; at 10× we'd shard.
- We have to remember to rotate keys (annual hygiene + emergency 5-min
  procedure documented in `docs/secrets-rotation.md`).

**Traded off:**
- 15-min AT means a stolen token has a 15-min usefulness window. We chose
  this over a longer AT + per-request blocklist hop. The compromise is
  acceptable because the AT is delivered over HTTPS-only channels and stored
  in `httpOnly` cookies on web / Keychain on native.
