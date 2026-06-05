# Runbook — Staff (ADMIN / SUPPORT / FINANCE / SUPER_ADMIN) authentication

How staff sign in (password → email-OTP **or** passkey), enroll/manage passkeys, the privileged-action
controls (step-up, dual-control, time-bound roles), and how to recover when a dependency is down.
Owner: Kirill. Covers Phases 1–4a; every feature flag here defaults **OFF** and is enabled per the
preconditions in the [Feature flags](#feature-flags) table + the [Go-live sequence](#go-live-enablement-sequence).

---

## Sign-in flow

**Step 1 — credentials.** `POST /api/v1/auth/staff/login` `{email, password}` → validates password +
**verified email** + staff role + not-locked. The server then resolves the **second factor by the
sticky method policy** and returns `{otpRequired, preAuthToken, mfaMethod}` (or tokens directly in
break-glass):

| Enrollment state | `mfaMethod` | Step 2 |
|---|---|---|
| ≥1 passkey enrolled | `WEBAUTHN` | passkey assertion (OTP **not** sent; OTP-verify is 403'd) |
| 0 passkeys | `EMAIL_OTP` | email-OTP (sent at step 1) |

**Step 2 — second factor** (each re-checks credential state, fail-closed):
- OTP: `POST /auth/staff/login/verify` `{preAuthToken, code}`.
- Passkey: `POST /auth/staff/login/webauthn/options` → `…/verify` `{preAuthToken, assertion}`.
- Recovery code: `POST /auth/staff/login/recovery` `{preAuthToken, recoveryCode}` (single-use; forces
  re-enrollment + alerts the owner).

If `mustChangePassword`, every `/admin|/support` call returns **409 PASSWORD_CHANGE_REQUIRED** until
`POST /auth/staff/password/change`. Password-alone and second-factor-alone are each insufficient.

**Sticky policy (the core rule):** once a staff member enrolls ≥1 passkey, the server **requires**
WebAuthn/recovery and **rejects** email-OTP (`403 MFA_METHOD_NOT_ALLOWED`, audited
`STAFF_OTP_BLOCKED_ENROLLED`) — re-openable only via the audited `allow-otp-fallback` break-glass flag.

---

## Passkeys (WebAuthn) — Phase 1

**Enrollment** (any authed staff): MFA-setup page `/auth/mfa-setup` → "Добавить passkey" →
`POST /app/me/mfa/register/options` → browser `navigator.credentials.create` → `…/register/verify`.
List/remove: `GET` / `DELETE /app/me/mfa/credentials/{id}`. Platform authenticators (Touch ID /
Windows Hello / Android/iOS) and cross-device phone-QR both work; **no YubiKey dependency** (sanctions-safe).

**Recovery codes:** `POST /app/me/mfa/recovery-codes` returns 10 one-time codes (shown once, SHA-256 at
rest, 80-bit). Store them safely — they're the fallback when the device is lost.

**🔴 rpId is IMMUTABLE.** `app.auth.staff.webauthn.rp-id` (`WEBAUTHN_RP_ID`) must be the registrable
apex covering both staff hosts — **`qleex.com`** in prod (covers admin.* + support.*). **Changing rpId
invalidates every enrolled passkey** → mass re-enrollment. Set it once, correctly. `WEBAUTHN_ORIGINS`
= the exact https staff origins (`https://admin.qleex.com,https://support.qleex.com`).
`WebAuthnStartupValidator` **refuses prod/staging boot** if rpId is still `localhost` or origins aren't https.

**Mandatory enrollment** is opt-in: `mfa-required=true` → un-enrolled staff get **409
MFA_ENROLLMENT_REQUIRED** on /admin+/support until they enroll. Flip it only at 100% enrollment
(watch the enrolled count first).

**Lost-all-factors root recovery** (passkey device gone AND recovery codes gone):
1. Verify the operator out-of-band.
2. On the VM, delete the user's passkeys + recovery codes so they revert to **email-OTP base**:
   `DELETE FROM webauthn_credentials WHERE user_id = '<uuid>'; DELETE FROM staff_recovery_codes WHERE user_id = '<uuid>'; UPDATE users SET must_reenroll_mfa = true WHERE id = '<uuid>';`
3. They now log in with email + email-OTP, then re-enroll a passkey. (If email-OTP is also down, combine
   with the OTP break-glass below.)

---

## Privileged-action controls

**Step-up (Phase 2a).** These mutations require a **fresh re-auth** (5-min single-use marker); the UI
opens a step-up modal first. Enrolled staff step up with a **passkey**
(`POST /app/me/auth/reauth/webauthn/options|verify`); others with OTP (`POST /app/me/auth/reauth`).
Gated: change role / status / platform-fee / fee-promotion, set staff password, staff create / reinvite /
change-email / remove, MFA credential-remove + recovery-regenerate, admin session-revoke, dual-control
approve/reject. Missing marker ⇒ **401** (reuses the ReAuth contract; the FE triggers step-up pre-emptively).

**Admin session management (Phase 2b).** `GET /admin/users/{id}/sessions`,
`POST .../{rowId}/revoke`, `POST .../revoke-all` (+ reason). Hierarchy guard: an actor may only touch a
**strictly-lower** role (an ADMIN can't revoke a SUPER_ADMIN's/ADMIN's/FINANCE's sessions; nobody via
the admin path on themselves). Surfaced on the admin user-detail page.

**Time-bound roles (Phase 3b).** `PATCH /admin/users/{id}/role-expiry` `{expiresAt|null, reason}`
(SUPER_ADMIN, never on SUPER_ADMIN). `StaffAccessExpiryScheduler` (every 5 min, runs regardless of
flags) downgrades expired staff → CLIENT, revokes sessions, audits `STAFF_ROLE_EXPIRED`, notifies; and
sends two-stage "expiring soon" warnings (7d then 1d). **Access review:** `GET /admin/staff/access-review`
(+ `.csv`) and the `/admin/access-review` page — role / granted-by / last-login / expiry. A daily
scheduler emails active SUPER_ADMINs a **quarterly** re-certification reminder (audit-deduped).

---

## Dual-control for high-privilege grants (Phase 3a)

When `dual-control-required=true`, granting **ADMIN / SUPER_ADMIN / FINANCE** (an escalation) doesn't
apply immediately — it queues a request a **different** SUPER_ADMIN must approve (two-operator).
Demotions, SUPPORT grants, and ADMIN↔FINANCE lateral moves stay single-step.

- Request: a SUPER_ADMIN calls `PATCH /admin/users/{id}/role` → response message says "queued"; the role
  is **not** applied yet (audit `ROLE_GRANT_REQUESTED`).
- Approve/reject: a **second** SUPER_ADMIN, «Админы» tab → pending queue → approve/reject (step-up +
  reason). Approval re-validates target + applies the role (`ROLE_GRANT_APPROVED`); it refuses if the
  target's role changed meanwhile (no silent downgrade) or the requester is no longer SUPER_ADMIN.
- Requests **expire** after `grant-request-ttl-hours` (72) — swept to EXPIRED.

**🔴 Bootstrap order (avoid deadlock).** A sole SUPER_ADMIN can't approve their own request → grants
deadlock. **Create the 2nd SUPER_ADMIN FIRST, then enable the flag.** `StaffGovernanceStartupValidator`
logs a WARN at boot if the flag is on with <2 active SUPER_ADMINs. Recovery if you deadlocked: set
`STAFF_DUAL_CONTROL_REQUIRED=false`, recreate the backend, create the 2nd SUPER_ADMIN, re-enable.

---

## Breached-password check (Phase 3c)

`breach-check-enabled=true` → staff passwords are checked against HIBP via k-anonymity (only the
SHA-1's first 5 chars leave the server; suffix matched locally). **Fail-OPEN**: any API error/timeout
skips the check — never blocks a password change. **Before enabling in prod, confirm
`api.pwnedpasswords.com` is reachable from the prod VM** (RU/Cloudflare egress); fallback is a
self-hosted pwned-hash set if it flakes. Metric `auth.password.breach_rejected`.

---

## Risk-based login alerting (Phase 4a)

`login-risk-alerts-enabled=true` → after a successful staff login the geo (SypexGeo/header city id) is
compared to the last one; a **new location** / **rapid relocation** (within `rapid-relocation-hours`, 6)
emits `STAFF_LOGIN_RISK` + metric `auth.staff_login_risk` + a security email to the owner and, if set,
`security-alert-email` (e.g. `security@qleex.com`). **Always fail-open** — detection, never a gate
(staff login is already 2FA). Requires the GeoIP layer (`app.geo.provider`) to be resolving.

---

## Staff IP allowlist (Phase 2c)

`app.security.staff-ip-allowlist` (CIDRs, empty = off) restricts the **admin/support hosts** to
allowlisted IPs; client IP is resolved XFF-spoof-safe. **Roll out log-only first**
(`staff-ip-allowlist-enforce=false` → audit `STAFF_IP_BLOCKED` + metric, no 403) for ~1 week, then flip
enforce. Allowlist the **corporate VPN egress**, not personal/home IPs (staff on dynamic IPs would lock
out). Break-glass if you locked yourself out: clear `STAFF_IP_ALLOWLIST` (or set enforce=false) + recreate
the backend.

---

## 🔴 BREAK-GLASS — email-OTP (Postbox) is down

Un-enrolled staff depend on email-OTP. If Postbox is unreachable they can't get past step 2 (enrolled
passkey users are unaffected). To restore **password-only** staff login WITHOUT a redeploy:

1. Verify the operator out-of-band (this weakens 2FA platform-wide).
2. Set `APP_AUTH_STAFF_OTP_REQUIRED=false` (Lockbox `qleex-prod-app-env`) + recreate the backend
   (`docker compose … up -d --force-recreate backend`). Step 1 then issues tokens directly.
3. **Re-enable** (`=true`) the moment Postbox recovers; remove the override after 30 days stable.

> For an enrolled staff member who must use email-OTP during an outage, `allow-otp-fallback=true`
> re-admits OTP for enrolled accounts (audited break-glass) — keep it OFF normally.

## "Root locked out" recovery
- Wrong-password lockout clears after `lockout-duration-minutes` (default 30).
- If the only SUPER_ADMIN forgot the password: `seed-admin.sh` is idempotent (no-op on existing root).
  Reset via SQL on the VM: set `password_hash` (bcrypt) + `must_change_password=true`, log in with the
  temp password, change it. If they also lost their passkey, see lost-all-factors above.

---

## Feature flags

All default **OFF**. Owner = Kirill. Rollback = flag off + recreate backend (no redeploy).

| Flag (`app.auth.staff.*` / `app.security.*`) | Env var | Default | Enable precondition |
|---|---|---|---|
| `webauthn.rp-id` / `webauthn.origins` | `WEBAUTHN_RP_ID` / `WEBAUTHN_ORIGINS` | `localhost` (dev) | Set to `qleex.com` + https staff origins **before first prod boot** (immutable) |
| `mfa-required` | — | false | 100% of active staff enrolled a passkey |
| `allow-otp-fallback` | — | false | Break-glass only (audited); keep OFF |
| `dual-control-required` | `STAFF_DUAL_CONTROL_REQUIRED` | false | ≥2 active SUPER_ADMINs (create the 2nd first) |
| `breach-check-enabled` | `STAFF_BREACH_CHECK_ENABLED` | false | HIBP reachable from prod VM |
| `login-risk-alerts-enabled` (+ `security-alert-email`) | `STAFF_LOGIN_RISK_ALERTS_ENABLED` (+ `STAFF_SECURITY_ALERT_EMAIL`) | false / "" | GeoIP resolving; security inbox monitored |
| `staff-ip-allowlist` / `…-enforce` | `STAFF_IP_ALLOWLIST` / `STAFF_IP_ALLOWLIST_ENFORCE` | empty / false | log-only ~1 week → enforce; VPN egress only |
| `otp-required` | `APP_AUTH_STAFF_OTP_REQUIRED` | true | Keep ON; OFF only as Postbox break-glass |

---

## Go-live enablement sequence

**Hard precondition: restore GitHub Actions billing + green CI before enabling ANY flag in prod.**
Until then, gate = full local `./gradlew ktlintCheck test` green twice + FE `tsc`/`eslint`/`vitest`.

1. Set `WEBAUTHN_RP_ID=qleex.com` + `WEBAUTHN_ORIGINS=https://admin.qleex.com,https://support.qleex.com`
   in Lockbox **before** the first prod boot (immutable).
2. Boot prod; seed the root SUPER_ADMIN (`seed-admin.sh`); create a **2nd** SUPER_ADMIN.
3. Regenerate `docs/openapi.json` from the running backend (`scripts/dump-openapi.sh`) + commit.
4. Wire Phase-4b alert rules (Grafana/Alertmanager) on the metrics/audit actions below; fire a test alert.
5. Enroll passkeys for all staff; watch the enrolled count.
6. Enable flags in this order, each after its precondition: `login-risk-alerts-enabled` →
   `staff-ip-allowlist` (log-only → enforce) → `breach-check-enabled` → `dual-control-required` →
   `mfa-required` (last, at 100% enrollment).
7. **Staging drills first** (rehearse, don't just read): flag-off rollback, recovery-code login, root
   lost-all-factors, dual-control bootstrap order.

---

## Observability (inputs for Phase-4b alert rules)

**Metrics:** `auth.staff_otp{stage}`, `auth.logins{provider=EMAIL,staff*}`,
`auth.staff_webauthn{stage=registered|verified|failed|clone_suspected|recovery_used|removed}`,
`auth.step_up.result{result,channel}`, `auth.staff_ip_blocked{mode}`, `auth.staff_login_risk{kind}`,
`auth.password.breach_check{result}` + `auth.password.breach_rejected`.

**Audit actions:** `STAFF_LOGIN(_FAILED)`, `STAFF_2FA_LOGIN`, `STAFF_2FA_WEBAUTHN_LOGIN`,
`STAFF_OTP_BLOCKED_ENROLLED`, `STAFF_ACCOUNT_LOCKED`, `STAFF_MFA_REGISTERED/REMOVED`,
`STAFF_RECOVERY_CODES_GENERATED`, `STAFF_RECOVERY_CODE_USED`, `STAFF_WEBAUTHN_CLONE_SUSPECTED`,
`STEP_UP_PASSED/FAILED`, `ADMIN_REVOKE_SESSION(_ALL_SESSIONS)`,
`ROLE_GRANT_REQUESTED/APPROVED/REJECTED/EXPIRED`, `STAFF_ROLE_EXPIRY_SET`, `STAFF_ROLE_EXPIRED`,
`STAFF_IP_BLOCKED`, `STAFF_LOGIN_RISK`, `STAFF_ACCESS_RECERT_REMINDER`.

**Suggested alerts** (wire in 4b): OTP-send failures >0 / 10 min (Postbox); staff-lockout spike;
OTP/WebAuthn verify-fail spike; `STAFF_WEBAUTHN_CLONE_SUSPECTED` any; `STAFF_RECOVERY_CODE_USED` any;
`STAFF_IP_BLOCKED` spike; step-up-fail spike; MFA-removal any; `STAFF_LOGIN_RISK` any; break-glass flag
flipped (`otp-required`/`allow-otp-fallback`).
