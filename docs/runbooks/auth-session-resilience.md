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

## ⚠️ Prerequisite — nginx must route the BFF to Next.js, not the backend

None of the above runs unless `/api/auth/*` actually reaches **Next.js (:3000)**.
The auth cookie-bridge is a set of Next.js BFF route handlers
(`/api/auth/{session,refresh,logout}`); `session` sets the `qleex_rt` HttpOnly
cookie at login, `refresh` reads it on F5. The Spring backend serves **only**
under `/api/v1/`.

**Root cause of the long-standing "logout on every F5" (fixed 2026-06-08, commit
`f46e4ee4`):** nginx had a `location ^~ /api/ { proxy_pass :8080 }` catch-all that
shadowed every Next.js BFF route into the Spring backend. The cookie was never set
at login and the F5 refresh always 401'd → logout. Months of *correct* FE/BE
session fixes had no effect because the BFF code never executed.

The config now makes `/api/v1/` the explicit backend boundary and lets all other
`/api/*` fall through to Next.js:

```nginx
location ^~ /api/v1/auth/ { ... proxy_pass http://127.0.0.1:8080; }  # backend
location ^~ /api/v1/      { ...  proxy_pass http://127.0.0.1:8080; }  # backend
location ^~ /api/         {       proxy_pass http://127.0.0.1:3000; }  # Next.js BFF
```

(nginx picks the longest matching `^~` prefix, so `/api/v1/*` stays on the backend.)
Source: `deploy/nginx/qleex.conf` + `deploy/nginx/qleex.conf.hardened`. **The live
VM file `/etc/nginx/sites-available/qleex.conf` is the HARDENED variant** — diff the
live file against `qleex.conf.hardened` before editing; keep a `.bak` and
`sudo nginx -t` before `systemctl reload nginx`.

**One-command check — is the BFF reachable?**
```bash
curl -sS -i -X POST https://qleex.com/api/auth/refresh \
  -H 'Origin: https://qleex.com' -H 'Content-Type: application/json' --data '{}' | head
```
- ✅ **Next.js (correct):** `content-type: application/json`, `vary: rsc, next-router-…`,
  body `{"error":"No session"}`. The BFF is running.
- ❌ **Spring (the bug):** `content-type: application/json;charset=ISO-8859-1`,
  `x-request-id`, CSP `default-src 'none'`. nginx is shadowing the BFF → fix routing.

**Caveat after fixing this:** anyone "logged in" before the fix has no `qleex_rt`
cookie (the `session` route never ran) → they must log in **once** more to get a
durable session. This is expected, not a regression.

## Logout — what it does and does NOT end (added 2026-07-20)

`POST /api/v1/auth/logout` deletes the refresh-token row behind the presented RT.
Before this existed, logout was cookie-only: the row stayed refreshable for its
full 30 days, so anyone holding a copy of the RT kept minting access tokens after
the user believed they were signed out.

Three properties operators need to know:

- **Access tokens survive up to 15 min.** There is no `sid`-keyed AT blocklist
  (`revokeAllBefore` is per-USER and would kill the person's other sessions), so
  an already-issued AT keeps working until it expires. Same honesty contract
  `/me/sessions` documents — the UI must say «Сеанс будет завершён в течение 15
  минут», never «выход выполнен на всех устройствах».
- **The RT is deliberately NOT marked as used.** A stale tab replaying it after
  logout is benign; marking it would trip reuse-detection and revoke the user's
  OTHER sessions.
- **The revoke hop is best-effort.** The BFF fires it and clears cookies without
  waiting (a slow backend must never leave a cookie alive after the user left).
  If it is skipped — rate limit, or the Redis breaker in `checkRateLimit` being
  open, which fails closed — the frontend logs
  `{"evt":"bff_logout_revoke_skipped"}`. A run of those means cookies are being
  cleared while rows survive: grep for it whenever `auth_logout_session_revoked`
  drops while sign-outs continue.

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
- `auth_refresh_device_changed` — a refresh presented a DIFFERENT non-null device
  id than the RT was bound to. Since 2026-07 device binding is a **detection
  signal, not a gate**: the session survives and the new id is adopted, so this
  counter (plus the `REFRESH_DEVICE_MISMATCH` audit row) is the only thing left
  watching that boundary. **Alert on a spike** — see `AuthDeviceIdChurn`. A
  handful a week is normal (reinstalls, cleared storage); a burst on one account
  is what a stolen-RT replay from another machine looks like. An ABSENT id is
  deliberately silent: it is the WebKit-ITP storage wipe, it self-repeats every
  refresh, and it is not an attack indicator.
- `auth_refresh_concurrent_rotation` — a cold-reload double-fire lost the
  rotation race. Benign and self-healing (409 → the BFF keeps the cookie), but a
  sustained rate means clients are firing refreshes in parallel far more than
  single-flight should allow.
- `auth_logout_session_revoked` — server-side logouts that actually deleted a
  row. Should track sign-out volume; a collapse to zero while users are still
  signing out means the BFF→backend revoke hop is failing (grep the frontend logs
  for `bff_logout_revoke_skipped`) and refresh-token rows are surviving logout.
- FE (analytics): `auth_bootstrap{outcome}` (~1/load, mostly `authenticated`);
  `auth_force_logout` (SLI → should be ~0 after this fix).
- Audit table: `audit_events.action = 'REFRESH_TOKEN_REUSE_DETECTED'` — should
  trend to ~0 for ordinary users after the fix (keep as a standing dashboard).

## Symptom → triage

**"Users report being logged out on refresh / randomly"**

0. **FIRST — is the BFF even reachable?** Run the `curl …/api/auth/refresh` check
   in the nginx-prerequisite section above. If it returns Spring fingerprints
   (`charset=ISO-8859-1` / `x-request-id`), nginx is shadowing the BFF into the
   backend — fix the routing first; the metrics below will all look "fine" because
   the session code never runs.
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
