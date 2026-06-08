# Runbook — Auth session resilience (F5 / reuse-leeway)

**Owner:** auth. **Review by:** 2026-12-01 (revisit the leeway flag + metrics).

What keeps a logged-in session alive across page reloads, multiple tabs, and the
client / master / admin / support subdomains — and how to operate the
refresh-token **reuse-leeway** grace window (ADR 0013).

## Architecture (one paragraph)

Access token (AT) lives in memory only (XSS-safe); the refresh token (RT) is an
HttpOnly `qleex_rt` cookie with `Domain=.qleex.com` (shared across subdomains).
On F5 the SPA enters `sessionStatus='bootstrapping'` and silently refreshes
(RT cookie → new AT). The backend rotates the RT on every refresh; a benign
race (multi-tab / retry / cookie-lag) that replays the just-rotated RT is
absorbed by the **reuse-leeway** grace window instead of revoking the session.

## The kill-switch / flag

- `REFRESH_REUSE_LEEWAY_SECONDS` (Lockbox `qleex-prod-app-env`), default **20**.
- **`0` = disabled** = exact legacy behaviour (instant revoke-on-reuse). This is
  the **runtime rollback**: set `0` in Lockbox → restart backend (~30 s). No
  code redeploy.
- Recommended prod value: **15–30 s**. Do not set large (widens the window in
  which a stolen RT is tolerated).

## Metrics (Prometheus / Micrometer)

- `auth_refresh_grace_hit` — benign races absorbed. Non-zero is normal/healthy.
- `auth_refresh_reuse_revoked` — real reuse → family revocation. **Alert on a
  spike** post-deploy (either a misbehaving leeway or an actual token-theft
  campaign).
- FE (analytics): `auth_bootstrap{outcome}` (~1/load, mostly `authenticated`);
  `auth_force_logout` (SLI → should be ~0 after this fix).
- Audit table: `audit_events.action = 'REFRESH_TOKEN_REUSE_DETECTED'` — should
  trend to ~0 for ordinary users after the fix (keep as a standing dashboard).

## Symptom → triage

**"Users report being logged out on refresh / randomly"**

1. Check `auth_force_logout` (FE) + `auth_refresh_reuse_revoked` (BE) trend. A
   correlated spike = the reuse race is firing.
2. Check `REFRESH_REUSE_LEEWAY_SECONDS` — if `0` (or unset → default 20), the
   grace is off/short. Confirm it's the intended value.
3. Check **Redis/Dragonfly health**. Grace + reuse markers live there. A read
   error is fail-safe (treated as cache-miss, never a mass-revoke), but if Redis
   is flapping, refreshes get denied (401 → re-auth) — users see logouts without
   a revocation spike. Fix Redis.
4. Check `qleex_rt` cookie attributes in DevTools (must be `Domain=.qleex.com`,
   `Path=/api/auth`, `Secure`, `HttpOnly`, `SameSite=Lax`). A host-only cookie
   re-introduces cross-subdomain logout (regression of fix 504c44e).
5. **Immediate mitigation if the grace is misbehaving:** set
   `REFRESH_REUSE_LEEWAY_SECONDS=0` (kill-switch) + restart — reverts to legacy
   revoke-on-reuse while you investigate.

**"Mass-logout across all devices for one user"** — that is a *deliberate*
family-revocation: a real RT-reuse outside the grace window or from a different
device (possible token theft). Check `REFRESH_TOKEN_REUSE_DETECTED` audit rows
for that `actorId`; advise the user to re-auth; this is the security feature
working.

## Deploy / canary (single prod backend instance)

1. Deploy backend with `REFRESH_REUSE_LEEWAY_SECONDS=0` (== current behaviour) →
   confirm healthy.
2. Flip to `20` in Lockbox → restart → watch `auth_refresh_grace_hit` (should
   appear) and `auth_refresh_reuse_revoked` (should NOT spike).
3. Then deploy the frontend (sessionStatus + request-gate + retry-once). FE
   degrades safely if BE is reverted (refresh 401 → retry once → null → logout).

Grace state is in shared Redis, so it survives a backend container restart
mid-window (an in-JVM cache would not — do not change that).
