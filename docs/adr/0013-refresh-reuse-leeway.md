# 0013 — Refresh-token rotation reuse-leeway (grace window)

- **Status:** Accepted (2026-06-08)
- **Context:** session-resilience workstream — "login drops on F5" across
  client / master / admin / support.

## Context

Refresh tokens are single-use and rotated on every `/api/v1/auth/refresh`
(RFC 6749 §10.4). Replaying an already-rotated RT triggered **immediate full
family-revocation** (delete all of the user's RTs + blocklist all outstanding
ATs on every device). That has **zero tolerance for concurrency**: a benign
client race — two tabs refreshing on F5, a network retry, or the
cookie-rotation-lag window — replays the just-rotated RT and nukes the whole
session. The SPA's access token is memory-only, so on F5 the app fires a silent
refresh; any second refresh in that window detonated the session → hard logout.

The frontend already serialises refresh per-tab (`inflightRefresh`) and
cross-tab (Web Locks + BroadcastChannel), but that is best-effort (browsers
without Web Locks, network retries, the cookie-landing gap). Top-tier auth
stacks (Auth0 "refresh token rotation reuse interval", Okta) add a **grace
window** so concurrency doesn't revoke.

## Decision

Add a short, device-bound **reuse-leeway** window. On rotation we set, in the
**shared Redis** store (same `StringRedisTemplate` as the existing reuse
marker), `refresh:grace:<oldHash> → deviceId` with TTL =
`app.jwt.refresh-reuse-leeway-seconds` (default **20**). On a refresh whose RT
is no longer active:

1. `checkGrace(oldHash, presentedDeviceId)` — if the marker exists **and** the
   device matches → reject **this one** request (401) **without** revocation.
   The legit caller retries with the already-rotated HttpOnly cookie and
   succeeds (the FE `doRefreshFetch` retries once on 401).
2. else → existing `checkReuse` → real reuse → family-revocation (unchanged).

`refresh-reuse-leeway-seconds: 0` is a **kill-switch** = exact pre-leeway
behaviour (no grace write/read, instant revoke-on-reuse). Test profile uses 0.

## Why this shape (vs Auth0's default)

- **No secrets at rest.** Grace stores only a `hash → deviceId` marker, never
  the rotated tokens. The replaying request gets a plain 401 and recovers via
  the rotated cookie — so a stolen RT replayed within the window does **not**
  receive a usable token (Auth0's "return the same token" would hand it over).
  This preserves the XSS-safe posture (AT in memory, RT in HttpOnly cookie).
- **Device-bound** → a replay from a different device gets no grace → revokes
  immediately. Narrow blast radius.
- **Fail-closed, never a revocation storm.** A grace **read** error is treated
  as a cache-miss (false), never as reuse. Only a *definite* `checkReuse` hit
  (marker present, read succeeded) revokes. A grace **write** failure is
  swallowed so it can't block rotation.

## Consequences

- A stolen RT replayed > leeway later (or from another device) is still caught
  and revokes the family — the security property holds, with ≤20 s tolerance.
- Grace state must live in the **shared** store (it does) so it survives a
  backend container restart mid-window; an in-JVM cache would defeat it.
- Runtime rollback without redeploy: set `REFRESH_REUSE_LEEWAY_SECONDS=0` in
  Lockbox + restart.
- Observability: counters `auth_refresh_grace_hit`, `auth_refresh_reuse_revoked`.

See: `RefreshTokenReuseService.kt`, `RefreshTokenService.kt`,
`docs/runbooks/auth-session-resilience.md`. FE counterpart: the axios
request-gate + `sessionStatus` model in `qleex-web`.
