# Phone Auth Toggle Runbook

**Owner:** backend (auth module) + frontend (auth surfaces)
**Default state:** OFF (both layers)
**Removal trigger:** when ИП is registered AND a real `SmsSender` (typically `SmscRuSender`) is wired, OR when Phase 2 Telegram Gateway lands and supersedes SMS as the OTP transport for phone numbers.

---

## Purpose

Phone-OTP auth is gated by a two-layer feature flag. Either side off is sufficient to disable the surface, but **both must move together** in normal operation. The backend flag is the security boundary; the frontend flag is UX.

| Layer | Flag | Effect when OFF |
|---|---|---|
| Backend | `app.auth.phone.enabled` (env `PHONE_AUTH_ENABLED`) | `POST /api/v1/auth/phone/{request,verify}` returns **404 Not Found**. `SmsSenderStartupValidator` bean is absent — boot succeeds without an `SmsSender` configured. Every disabled-endpoint hit increments `auth.phone.disabled_hits` and writes a `PHONE_AUTH_DISABLED_HIT` audit event with hashed IP/UA. |
| Frontend | `NEXT_PUBLIC_PHONE_AUTH_ENABLED` | Phone tab is hidden from /auth, /master/auth, /admin/auth, /support/auth. `PhoneInput` is dynamic-imported and never enters the /auth bundle. `useAuthFlow` coerces initial mode + `reset()` to `'email'` and refuses `switchMode('phone')`. |

---

## Pre-flip checklist (BLOCKING — do before enabling)

### 1. Phone-only user lockout audit

Before turning the flag OFF on prod (the launch state) — or on any flip — run
the helper script. It encapsulates the SQL below and prints decision guidance:

```bash
# Local dev DB:
bash scripts/check-phone-only-users.sh

# Against prod (set DATABASE_URL from Lockbox first):
DATABASE_URL='postgres://qleex:***@<prod-host>:5432/qleex' \
  bash scripts/check-phone-only-users.sh

# Print the actual rows (capped at 200) — review before flipping:
bash scripts/check-phone-only-users.sh --list

# JSON for Slack bot / Grafana annotation:
bash scripts/check-phone-only-users.sh --json
```

The script is a thin wrapper around this query (kept here as the authoritative
reference — `user_auth_identities.provider` enum is the only schema dependency):

```sql
SELECT COUNT(*) AS phone_only_count
FROM users u
WHERE NOT EXISTS (
  SELECT 1 FROM user_auth_identities uai
  WHERE uai.user_id = u.id
    AND uai.provider IN ('EMAIL', 'TELEGRAM', 'GOOGLE', 'APPLE')
);
```

**Decision matrix:**

- Result `0` → exit 0, safe to proceed.
- Result `1..50` → exit 1, manual recovery. Email each user (use `--list` to
  get the row set) with either: (a) a magic-link they redeem to attach an
  email identity, or (b) explicit instructions to bind Telegram via the
  bot's `/start` command. Document the chosen path + sent-count in the
  toggle PR description.
- Result `>50` → exit 1, **block the flip**. None of the three recovery
  paths below are wired in code today — they have to be built first if the
  count is high enough that manual support is unrealistic.
  - **Option A — mass email campaign**: assumes deliverability is healthy
    (see step 3 below). Requires either a stored email address (which by
    definition these users lack) or scraping a recoverable address from
    booking history / Telegram. Useful at the long tail.
  - **Option B — admin "set email on behalf" endpoint**: NOT YET BUILT.
    Spec would be `POST /admin/users/{id}/identities` adding an EMAIL
    identity with an admin-actor audit row. Estimate: 0.5 dev-day to
    implement + tests + audit-action enum entry. Use this when the flip
    happens and a phone-only user contacts support post-flip.
  - **Option C — Telegram bot bypass**: NOT YET BUILT. Spec would be a
    new `/bypass` command on `@QleexBot` that, when the chat ID is bound
    to a phone-only user, sends a magic-link via Telegram inline. Only
    usable if `telegram_client_chat_id` or `telegram_master_chat_id` is
    populated (the `--list` output shows this per row in the `tg_linked`
    column). Estimate: 0.5 dev-day.

### 2. Email rate limit headroom

When phone is OFF, email becomes the only non-Telegram OTP path. Confirm that
`app.auth.otp.*` per-IP and per-identifier limits in `application.yml`
tolerate ~100 % of historical auth traffic (previously split between phone and
email). If saturation risk → raise limits in the same PR.

### 3. Email deliverability

- Provider: `YandexPostboxEmailProvider` via Yandex Cloud Postbox (SES-compatible).
- Verify SPF / DKIM / DMARC on `qleex.com`.
- Check bounce rate to RU domains (mail.ru, yandex.ru). If unmeasured, add the metric BEFORE the flip — email becomes load-bearing the moment phone goes off.

### 4. SMS sender readiness (for ENABLING)

If you are turning the flag ON:
- `SMSC_RU_ENABLED=true`
- `SMSC_RU_APIKEY` set in Lockbox
- `SMSC_RU_SENDER` set (pre-registered Latin sender ID, max 11 chars)
- Or alternatively: Telegram Gateway is fully configured (Phase 2)

---

## Enable procedure (OFF → ON)

1. Stage the SMS provider credentials in Lockbox / env first (`SMSC_RU_*`).
2. Backend: set `PHONE_AUTH_ENABLED=true`, redeploy. `SmsSenderStartupValidator` runs on boot and will refuse to start without a real `SmsSender` bean — confirm `SmscRuSender` is wired.
3. Verify backend live state:
   ```
   curl https://api.qleex.com/actuator/info | jq .app.phoneAuthEnabled  # → true
   curl -X POST https://api.qleex.com/api/v1/auth/phone/request \
     -H 'Content-Type: application/json' \
     -d '{"phone":"+79000000000"}'  # → 200 (test-pattern phone) or 400
   ```
4. Frontend: set `NEXT_PUBLIC_PHONE_AUTH_ENABLED=true` in deploy env, trigger rebuild.
5. Verify frontend live state:
   ```
   curl https://qleex.com/api/runtime-config | jq .phoneAuthEnabled  # → true
   ```
6. Smoke test phone OTP login on each of: `/auth` (client), `/master/auth`, `/admin/auth`, `/support/auth`.
7. Unskip the phone E2E tests:
   - `e2e/auth.spec.ts` (3 tests)
   - `e2e/signup-acceptance.spec.ts` (3 tests)
   - `e2e/mobile-regression.spec.ts` (1 test)

---

## Disable procedure (ON → OFF)

1. Run pre-flip checklist above.
2. Backend: set `PHONE_AUTH_ENABLED=false`, redeploy.
3. Verify:
   ```
   curl https://api.qleex.com/actuator/info | jq .app.phoneAuthEnabled  # → false
   curl -X POST https://api.qleex.com/api/v1/auth/phone/request \
     -H 'Content-Type: application/json' \
     -d '{"phone":"+79991234567"}'  # → 404 Not Found
   ```
4. Frontend: unset `NEXT_PUBLIC_PHONE_AUTH_ENABLED` (or set to `false`), rebuild.
5. Verify:
   ```
   curl https://qleex.com/api/runtime-config | jq .phoneAuthEnabled  # → false
   ```
6. Smoke email-OTP login on each of the four auth surfaces.
7. Monitor `auth.phone.disabled_hits` for 24h post-deploy. Alert threshold: **>10 hits/min sustained for 5 min** → likely stale clients or scanner activity.

---

## Rollback

- **Revert PR** in each repo (one commit per repo) — restores the prior behaviour. Endpoints + UI return; validator wakes up — must have real `SmsSender` configured for prod boot.
- **Re-enable in place** — see Enable procedure above (~15 min backend redeploy + ~10 min frontend rebuild on Vercel-class platforms).

---

## Observability

| Signal | Where | Threshold |
|---|---|---|
| `auth.phone.disabled_hits{endpoint}` counter | Micrometer → Grafana | Alert at >10 / min for 5 min |
| `PHONE_AUTH_DISABLED_HIT` audit row | `audit_events` table | Forensic only — no live alert |
| Boot log `phone-auth=disabled, sms-validator skipped` | App stdout (Loki) | Verify on every deploy |
| `info.app.phoneAuthEnabled` | `/actuator/info` | Operator probe |
| `phoneAuthEnabled` in runtime config | `/api/runtime-config` on FE | Drift detection (must match backend) |

Flag drift between FE and BE is the most likely failure mode. Set an alert if `FE_phoneAuthEnabled != BE_phoneAuthEnabled` for >5 min.

---

## Code references

- **Backend flag:** `Qleex/src/main/kotlin/com/qleex/auth/PhoneAuthFeatureFlag.kt`
- **Backend properties:** `Qleex/src/main/kotlin/com/qleex/auth/PhoneAuthProperties.kt`
- **404 exception:** `Qleex/src/main/kotlin/com/qleex/auth/PhoneAuthDisabledException.kt`
- **Gated controller:** `Qleex/src/main/kotlin/com/qleex/auth/AuthController.kt` (`requestPhoneOtp` + `verifyPhoneOtp`)
- **Gated validator:** `Qleex/src/main/kotlin/com/qleex/auth/sender/SmsSenderStartupValidator.kt`
- **YAML wiring:** `Qleex/src/main/resources/application.yml` (`app.auth.phone.enabled` + `info.app.phone-auth-enabled`)
- **Frontend flag:** `qleex-web/src/lib/features.ts` (`isPhoneAuthEnabled`)
- **Frontend runtime probe:** `qleex-web/src/app/api/runtime-config/route.ts`
- **Backend tests:** `Qleex/src/test/kotlin/com/qleex/auth/PhoneAuthFeatureFlagTest.kt` + `AuthControllerPhoneFlagOffTest.kt`
- **Frontend tests:** `qleex-web/src/lib/__tests__/features.test.ts` + `useAuthFlow.test.ts` (flag-off describe block)
- **E2E:** `qleex-web/e2e/auth-email-only.spec.ts`
