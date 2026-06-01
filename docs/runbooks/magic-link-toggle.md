# Magic-Link Sign-In Toggle Runbook

**Owner:** backend (auth module) + frontend (auth surfaces)
**Default state:** OFF (both layers)
**Removal trigger:** keep the flag — magic-link is a permanent alternative sign-in
method. The flag stays as a kill-switch; remove it only if the feature is retired
entirely (it won't be in normal operation).

---

## Purpose

Passwordless email **magic-link** sign-in. The user enters their email, receives a
one-click link, and is signed in (or routed into two-stage registration for a new
account). It is a convenience layer **on top of** email-OTP — OTP stays the
always-available cross-device / scanner fallback and is never gated by this flag.

Gated by a two-layer feature flag. Either side OFF is sufficient to disable the
surface, but **both must move together** in normal operation. The backend flag is
the security boundary; the frontend flag is UX. Magic-link is **CLIENT/MASTER only**
— staff (admin/support) are always excluded regardless of the flag.

| Layer | Flag | Effect when OFF |
|---|---|---|
| Backend | `app.auth.magic-link.enabled` (env `MAGIC_LINK_ENABLED`) | `POST /api/v1/auth/email/magic-link/{request,verify}` return **404 Not Found** (`MagicLinkFeatureFlag.require`). The 404 is indistinguishable from "feature doesn't exist", so it can't be enumerated. |
| Backend (always) | — | An admin/support sub-site (`StaffAudience.fromHost`) **always** gets 404 on these endpoints, even with the flag ON. A staff *account* that reaches verify on a client/master host is hard-blocked by `rejectStaffMagicLink` → generic 401 + `MAGIC_LINK_STAFF_BLOCKED` audit. |
| Frontend | `NEXT_PUBLIC_MAGIC_LINK_ENABLED` (build-time) | The "Войти по ссылке на email" button is hidden in the client `AuthSheet` (`AuthIdentifierStep`) and the master `MasterAuthPage`. The `/auth/magic` landing renders "Вход по ссылке недоступен" and routes to `/auth`. |

> **Frontend flag is build-time**, baked into the bundle via `NEXT_PUBLIC_*` —
> unlike phone-auth there is **no** `/api/runtime-config` echo. A change requires a
> rebuild + redeploy, not just an env flip on a running instance.

---

## Configuration (`app.auth.magic-link.*`)

| Property | Env var | Default | Meaning |
|---|---|---|---|
| `enabled` | `MAGIC_LINK_ENABLED` | `false` | Master switch (404 when off). |
| `ttl-seconds` | `MAGIC_LINK_TTL_SECONDS` | `600` (10 min) | Link lifetime. Short enough to bound a leaked/forwarded link; the email copy ("Ссылка действует N минут") is derived from this value so it never drifts. Min 60. |
| `request-limit` | `MAGIC_LINK_REQUEST_LIMIT` | `5` | Max link requests per identifier within the window. |
| `request-limit-window-seconds` | `MAGIC_LINK_REQUEST_WINDOW_SECONDS` | `600` | Rate-limit window. Also the retention horizon — the cleanup sweep deletes rows older than this. |
| `cooldown-seconds` | `MAGIC_LINK_COOLDOWN_SECONDS` | `60` | Min gap between successive requests for one identifier. |

Rate-limit / cooldown throws are **per-identifier** and reveal nothing about
account existence (`request` always sends for any syntactically valid email —
unified sign-in/sign-up, no enumeration channel).

---

## Pre-flip checklist (BLOCKING — do before ENABLING)

### 1. `EMAIL_COMPONENTS_TOKEN` is valid (BLOCKING)

The `magic-link-login` template is part of `@qleex/email-components` (private git
dep). If the token is expired, backend CI is red at `npmInstall` and the template
won't compile/deploy. Confirm the token is current in **both** repos before
enabling:

```bash
gh secret list -R qleex-git/Qleex     | grep EMAIL_COMPONENTS_TOKEN
gh secret list -R qleex-git/qleex-web | grep EMAIL_COMPONENTS_TOKEN
```

See `docs/runbooks/email-components-upgrade.md §CI authentication`.

### 2. Email deliverability (magic-link is load-bearing once ON)

- Provider: `YandexPostboxEmailProvider` via Yandex Cloud Postbox (SES-compatible).
- Verify SPF / DKIM / DMARC on `qleex.com`.
- The send hardcodes `ConfigurationSet.TRANSACTIONAL_UNTRACKED` (no Open/Click
  events on a sign-in link, regardless of ANALYTICS consent — same as OTP). Confirm
  the UNTRACKED config set is provisioned in Postbox.
- Check bounce rate to RU domains (mail.ru, yandex.ru). A bounced magic-link =
  a user who can't sign in via this path (OTP still works as fallback).

### 3. Turnstile

- The request endpoint verifies a Turnstile token bound to action
  `magic_link_request` (`TurnstileActions.MAGIC_LINK_REQUEST`). The FE widget on
  the magic-link step mints its own token with that action — an EMAIL_OTP_REQUEST
  token from the identifier step would be rejected by the server-side action match.
- If `TURNSTILE_ENABLED=false`, `TurnstileService.verify` returns `true`
  (bypass) — acceptable for local/dev only. For prod, `TURNSTILE_ENABLED=true`
  with `TURNSTILE_SECRET_KEY` set.

### 4. Rate-limit headroom

The magic-link limits are independent of `app.auth.otp.*`. Defaults (5 / 10 min
per identifier, 60 s cooldown) match OTP-class abuse limits. Raise in the same PR
only if you expect a burst (e.g. a re-engagement campaign that funnels into
magic-link).

---

## Enable procedure (OFF → ON)

1. Confirm pre-flip checklist (esp. `EMAIL_COMPONENTS_TOKEN`).
2. Backend: set `MAGIC_LINK_ENABLED=true`, redeploy.
3. Verify backend live state:
   ```bash
   curl -s https://api.qleex.com/api/v1/public/config \
     | jq .data.featureFlags.magicLinkEnabled            # → true

   # Request endpoint reachable (always 200 — unified send, no enumeration):
   curl -s -o /dev/null -w '%{http_code}\n' \
     -X POST https://api.qleex.com/api/v1/auth/email/magic-link/request \
     -H 'Content-Type: application/json' \
     -H 'Host: qleex.com' \
     -d '{"email":"smoke@example.com"}'                  # → 200 (or 400 if CAPTCHA on)

   # Staff host stays 404 even with the flag ON:
   curl -s -o /dev/null -w '%{http_code}\n' \
     -X POST https://api.qleex.com/api/v1/auth/email/magic-link/request \
     -H 'Content-Type: application/json' \
     -H 'Host: admin.qleex.com' \
     -d '{"email":"smoke@example.com"}'                  # → 404
   ```
4. Frontend: set `NEXT_PUBLIC_MAGIC_LINK_ENABLED=true` in the deploy env, trigger a
   **rebuild** (build-time flag — an env flip alone does nothing on a running build).
5. Smoke test on `/auth` (client) and `/master/auth`: the "Войти по ссылке на email"
   button appears in email mode → request → check inbox (or MockEmailProvider in
   non-prod) → click link → land on `/auth/magic` → "Подтвердить вход" → signed in.
   Confirm the link uses a `#token=` **fragment** (not `?token=`).
6. Confirm `/auth/magic` is NOT reachable with the button on admin/support hosts.

---

## Disable procedure (ON → OFF)

1. Backend: set `MAGIC_LINK_ENABLED=false`, redeploy.
2. Verify:
   ```bash
   curl -s https://api.qleex.com/api/v1/public/config \
     | jq .data.featureFlags.magicLinkEnabled            # → false
   curl -s -o /dev/null -w '%{http_code}\n' \
     -X POST https://api.qleex.com/api/v1/auth/email/magic-link/verify \
     -H 'Content-Type: application/json' -H 'Host: qleex.com' \
     -d '{"token":"x"}'                                  # → 404
   ```
3. Frontend: set `NEXT_PUBLIC_MAGIC_LINK_ENABLED=false` (or unset), rebuild.
4. Confirm the button is gone from `/auth` and `/master/auth`, and `/auth/magic`
   renders "недоступен".
5. **Retention keeps running.** `MagicLinkCleanupScheduler` runs every 10 min
   **regardless of the flag** — rows issued during the ON window keep getting
   purged (152-ФЗ: email identifier is PII). Don't expect the table to need manual
   cleanup after a flag-OFF.

---

## Rollback

- **Revert PR** in each repo (one commit per repo) — restores prior behaviour.
  Backend endpoints re-gate; FE button reappears/disappears per the reverted flag.
- **Re-enable / re-disable in place** — see the procedures above (~15 min backend
  redeploy + ~10 min frontend rebuild). The flag is the kill-switch; no data
  migration is involved either way.

---

## Observability

| Signal | Where | Meaning / threshold |
|---|---|---|
| `auth.magic_link.requested` counter | Micrometer → Grafana | Volume of link requests. |
| `auth.magic_link.verified` counter | Micrometer → Grafana | Successful consumes. `verified / requested` = conversion. |
| `auth.magic_link.verify_failed` counter | Micrometer → Grafana | **Invalid-on-first-use is the scanner signal.** A spike vs `requested` ⇒ email-security link-prefetchers (SafeLinks/Proofpoint) burning tokens, or brute-force. Investigate if it rises sharply relative to `verified`. |
| `auth.magic_link.device_mismatch` counter | Micrometer → Grafana | Link opened from a different IP-prefix/UA than requested. Soft signal — never blocks; feeds the abuse dashboard. |
| `auth.magic_link.staff_blocked{role}` counter | Micrometer → Grafana | A staff account hit verify on a client/master host and was hard-blocked. Should be ~0; non-zero ⇒ investigate (mis-provisioned account or probing). |
| `MAGIC_LINK_REQUESTED` / `MAGIC_LINK_VERIFIED` / `MAGIC_LINK_VERIFY_FAILED` / `MAGIC_LINK_DEVICE_MISMATCH` / `MAGIC_LINK_STAFF_BLOCKED` audit rows | `audit_events` table | Forensic. Identifier is **masked** (`IdentifierMasker`); the raw token is **never** logged. |
| `magic-link-cleanup` scheduled job | `ScheduledJobExecutor` metrics / Loki | Retention sweep health (every 10 min, `JobCategory.RETENTION`). |

> **Flag drift** between FE (build-time) and BE is the most likely operational
> failure. There is no FE runtime echo, so confirm both at deploy time:
> `/api/v1/public/config → featureFlags.magicLinkEnabled` (BE) must match the
> `NEXT_PUBLIC_MAGIC_LINK_ENABLED` baked into the live FE build.

---

## Code references

- **Backend flag:** `Qleex/src/main/kotlin/com/qleex/auth/magiclink/MagicLinkFeatureFlag.kt`
- **Backend properties:** `Qleex/src/main/kotlin/com/qleex/auth/magiclink/MagicLinkProperties.kt`
- **Token store / service:** `MagicLinkService.kt`, `MagicLinkToken.kt`, `MagicLinkTokenRepository.kt` (same package)
- **Cleanup scheduler:** `MagicLinkCleanupScheduler.kt` (same package)
- **Migration:** `Qleex/src/main/resources/db/migration/V74__magic_link_tokens.sql`
- **Wiring (request/verify, staff-block, context-authority):** `Qleex/src/main/kotlin/com/qleex/auth/AuthService.kt` (`requestMagicLink` / `verifyMagicLink` / `rejectStaffMagicLink`)
- **Gated controller:** `Qleex/src/main/kotlin/com/qleex/auth/AuthController.kt` (`requestMagicLink` + `verifyMagicLink`, lines ~166-204)
- **Email send (UNTRACKED):** `Qleex/src/main/kotlin/com/qleex/notifications/transport/MagicLinkEmailService.kt`
- **Config exposure:** `Qleex/src/main/kotlin/com/qleex/config/PublicConfigController.kt` + `PublicConfigDto.kt` (`featureFlags.magicLinkEnabled`)
- **Turnstile action:** `Qleex/src/main/kotlin/com/qleex/security/TurnstileActions.kt` (`MAGIC_LINK_REQUEST`)
- **YAML wiring:** `Qleex/src/main/resources/application.yml` (`app.auth.magic-link.*`)
- **PII erasure on account deletion:** `Qleex/src/main/kotlin/com/qleex/users/AccountDeletionService.kt` (purges `magic_link_tokens` by identifier)
- **Frontend flag:** `qleex-web/src/lib/features.ts` (`isMagicLinkEnabled`)
- **Frontend landing:** `qleex-web/src/app/auth/magic/page.tsx` + `layout.tsx` (fragment-token, explicit-confirm, `Referrer-Policy: no-referrer`, noindex)
- **Frontend client surface:** `qleex-web/src/hooks/useAuthFlow.ts` (`goToMagicLink` / `submitMagicLink` / `verifyMagicLinkToken`) + `src/components/auth/steps/AuthMagicLinkStep.tsx` / `AuthMagicLinkSentStep.tsx`
- **Frontend master surface:** `qleex-web/src/features/auth/MasterAuthPage.tsx` (bespoke `magic-link` / `magic-link-sent` steps)
- **Backend tests:** `Qleex/src/test/kotlin/com/qleex/auth/magiclink/MagicLinkServiceTest.kt` + `integration/MagicLinkAuthIntegrationTest.kt` (5/5 Testcontainers)
- **Frontend tests:** `qleex-web/src/app/auth/magic/__tests__/page.test.tsx`

---

## Related runbooks / decisions

- `docs/runbooks/phone-auth-toggle.md` — the two-layer-flag pattern this mirrors.
- `docs/runbooks/email-components-upgrade.md` — `EMAIL_COMPONENTS_TOKEN` rotation.
- Staff are OTP/password only by policy — magic-link is never offered to admin/support.
