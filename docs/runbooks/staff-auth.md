# Runbook — Staff (ADMIN/SUPPORT) authentication

How staff sign in, how they're provisioned, and how to recover when the 2FA dependency
(email-OTP via Postbox) is down. Owner: Kirill.

## Sign-in flow (every staff login)
1. `POST /api/v1/auth/staff/login` `{email, password}` → validates password + **verified email** +
   role + not-locked → sends an **email-OTP** + returns a short-lived `preAuthToken`.
2. `POST /api/v1/auth/staff/login/verify` `{preAuthToken, code}` → verifies the OTP → issues tokens.
   If `mustChangePassword`, the response flags it and every `/admin|/support` call returns
   **409 PASSWORD_CHANGE_REQUIRED** until `POST /api/v1/auth/staff/password/change`.

Password-alone and OTP-alone are each insufficient. OTP is sent only after the password check.

## Provisioning (who can add whom)
- **SUPER_ADMIN** → invite/remove **ADMIN** (and SUPPORT).
- **ADMIN** → invite/remove **SUPPORT** only.
- Invite: `POST /api/v1/admin/staff {email,name,role}` creates the user with an **unverified** email
  identity + a **temporary password** (must-change) + emails a **confirm-email link** (24 h) +
  the temp password. **Login is blocked until the link is consumed** (`/auth/staff/confirm-email`).
- `POST /api/v1/admin/staff/{id}/reinvite` re-issues the link + a fresh temp password.
- `DELETE /api/v1/admin/staff/{id}` demotes to CLIENT + revokes sessions + the pending invite.
- Bans/suspends: `PATCH /api/v1/admin/users/{id}/status` — an ADMIN cannot ban a peer ADMIN or any
  SUPER_ADMIN; the last SUPER_ADMIN cannot be blocked.

## Root SUPER_ADMIN (first account)
Seeded out-of-band (no inviter): `deploy/scripts/seed-admin.sh <email> "<Name>"` → SUPER_ADMIN +
auto-verified email + a printed temporary password (force-change on first login). Run once.

## 🔴 BREAK-GLASS — Postbox / email-OTP is down
Every staff login depends on the email-OTP. If Postbox is unreachable, NO staff can log in
(including root). To restore password-only staff login WITHOUT a redeploy:

1. Set `APP_AUTH_STAFF_OTP_REQUIRED=false` (env / Lockbox `qleex-prod-app-env`) and recreate the
   backend container (`docker compose ... up -d --force-recreate backend`). Staff then sign in with
   **email + password only** (step 1 issues tokens directly).
2. Verify the operator's identity out-of-band before doing this (it weakens 2FA platform-wide).
3. **Re-enable** (`APP_AUTH_STAFF_OTP_REQUIRED=true`) the moment Postbox recovers. Remove the flag
   override after 30 days of stable prod logins.

> Turnstile on the staff login page is defence-in-depth, not the primary control. If Turnstile
> becomes unreachable from RU, set `TURNSTILE_ENABLED=false` similarly (password+OTP remain).

## "Root locked out" recovery
- Wrong-password lockout clears after `app.auth.staff.lockout-duration-minutes` (default 30).
- If the only SUPER_ADMIN forgot the password: re-run `seed-admin.sh` is a **no-op** on an existing
  root (idempotent). Reset via SQL on the VM: set `password_hash` (bcrypt) + `must_change_password=true`
  for the root user, then log in with the temp password and change it.

## Observability
Metrics: `auth.staff_otp{stage=sent|verified|failed}`, `auth.logins{provider=EMAIL,staff*}`.
**Alert**: staff OTP-send failures > 0 over 10 min ⇒ staff lockout imminent (Postbox issue).
