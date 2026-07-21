# Identity-Management Flag — Enable Runbook

**Owner:** backend (`auth/identity` module) + ops
**Default state:** OFF (`IDENTITY_MANAGEMENT_ENABLED=false`, master `application.yml`)
**Effective state:** OFF in every profile until the flip below.
**Removal trigger:** ≥30 days green SLOs in prod with the flag ON. The flag stays as an emergency kill-switch.

> **🚨 FE Hide Status.** Two finer-grained FE flags decide which provider
> rows render inside "Подключённые сервисы" (both default OFF, both
> env-driven in `qleex-web/src/lib/features.ts`):
> - **Google + Apple** rows + GIS/AppleID SDK scripts — gated by
>   `isOAuthIdentityConnectEnabled()` → `NEXT_PUBLIC_OAUTH_IDENTITY_CONNECT_ENABLED`.
>   (2026-05-27 product decision; was hardcoded `false`, converted to env
>   2026-06-07 — behaviour unchanged, var unset → false.)
> - **Telegram** row — gated by `isTelegramAuthEnabled()` →
>   `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED` (added 2026-06-07). The **same** flag
>   also hides the "Войти через Telegram" button in the client auth modal
>   (`AuthSheet`) and the "Открыть Telegram-бот" CTA on the home page. It does
>   NOT affect Telegram Mini App auto-auth (initData) or Telegram notifications.
>
> If **both** flags are off the section has nothing to show and
> `<ConnectedAccountsSection>` renders `null` even when
> `IDENTITY_MANAGEMENT_ENABLED=true`. Backend endpoints stay shipped (auth-side
> OAuth login is unaffected). See **§ OAuth-row re-enablement** and
> **§ Telegram-row / Telegram-login re-enablement** at the bottom.

---

## Purpose

`app.identity.management.enabled` (env `IDENTITY_MANAGEMENT_ENABLED`) gates
the entire connected-accounts surface:

- Authenticated: `GET /me/identities`, `POST /me/identities/connect-nonce`,
  `POST /me/identities/connect/{google|apple|telegram}`,
  `DELETE /me/identities/{provider}`

`IdentityManagementController` registers via `@ConditionalOnProperty`;
when OFF the controller bean is absent and every route returns **404 Not
Found**.

**Independent of** `app.auth.oauth.{google,apple}.enabled` (login flag) —
connect/google additionally checks `oauth.google.enabled` because a
disabled provider can't issue id_tokens we'd trust.

When ON, a user can:
- List their current identities (`/profile/security` → "Подключённые сервисы")
- Connect Google / Apple via SDK pickers (server-issued nonce + id_token verify)
- Connect Telegram via bot deeplink (`/start link_<token>`)
- Disconnect any non-EMAIL/non-PHONE identity (≥1 verified must remain)

---

## Pre-flip checklist (BLOCKING)

1. **Backend prereqs deployed.** Latest master must include commits:
   - `1f79c9a` Step 1 (ReauthController) — without this, step-up can't be set
   - `f1e65be` Step 2 (staff-block GOOGLE/APPLE/TELEGRAM) — closes the OAuth-as-login bypass
   - `096b3d2` + `0513fe5` Step 4 (identity backend + tests)

2. **OAuth provider id_tokens verifiable.** Confirm:
   - `app.auth.oauth.google.enabled=true` AND `GOOGLE_CLIENT_ID` set in Lockbox
   - `app.auth.oauth.apple.enabled=true` AND `APPLE_CLIENT_ID` set in Lockbox
   - OR explicit decision to ship Telegram-only first (then disable the
     Google/Apple buttons via leaving the client-ids empty on FE).

3. **Telegram bot username configured.** `app.telegram.clientBot.username`
   and `masterBot.username` non-blank (verify with `curl /actuator/configprops |
   jq '.[].properties | select(.prefix=="app.telegram")'`).

4. **`SuspiciousActivitySignals` Redis reachable.** Burst-detector (3/10min)
   + suspicious-pattern detectors (after-password / after-device-change)
   read from Redis. `redis-cli -h $REDIS_HOST PING` must return PONG.

5. **`LifecycleEmailService` template + SmsSender wired.** The post-connect
   alert needs at least one delivery channel:
   - `email-management` flag ON → uses `new-device-login` template
   - SMS fallback for phone-only users → SmsSenderStartupValidator green
   - Both off → users connecting see no alert (CRITICAL audit fires —
     monitor `identity.alert.no_channel`)

6. **Grafana wiring:**
   - `identity.management.action{action, result=success|rejected|tampered|error}`
     — alert on `tampered` rate > 0 (id_token replay attempts) and on
     `error` rate spike (broken provider).
   - `identity.management.staff_blocked{role, provider}` — alert on rate > 0
     (staff probing the surface).
   - `identity.suspicious_pattern{pattern=identity_connect_after_password|identity_connect_after_device_change|disconnect_burst}`
     — burst alert on `disconnect_burst` (account-takeover signature).
   - `auth.oauth.staff_blocked{role, provider}` — staff trying to LOG IN
     via a (somehow) attached OAuth identity.
   - `auth.step_up.result{result, channel}` — failed step-up spike =
     credential-stuffing on the OTP endpoint.

7. **CSP allowlist verified post-deploy.**
   ```
   curl -sI https://<host>/profile/security | grep -i content-security-policy
   ```
   Must contain `script-src` with `accounts.google.com` and
   `appleid.cdn-apple.com`, `connect-src` with both plus
   `oauth2.googleapis.com` and `appleid.apple.com`, `frame-src` with
   `accounts.google.com`. Open DevTools on the security page after flag-on
   — zero CSP-violation warnings.

8. **RU-reachability for SDK origins.** Google Identity Services
   (`accounts.google.com`) and AppleID JS (`appleid.cdn-apple.com`) load
   from US-hosted infra. Connectivity from RU residential ISPs is not
   guaranteed; some users may see broken Google/Apple connect buttons.
   Decision: deferred to product — current stance is "best effort, TG is
   the primary connect-channel for RU users." If reachability becomes a
   complaint vector, fall back to disabling Google/Apple SDK in FE (clear
   their client-ids in env).

9. **FE deploy paired with backend flag-on.** Set
   `NEXT_PUBLIC_IDENTITY_MANAGEMENT_ENABLED=true` in the qleex-web env at
   the same deploy as backend flag-on. Without it the FE section never
   renders even though backend is responding (no functional break, just
   missing UI). **Also set `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED=true`** (and/or
   `NEXT_PUBLIC_OAUTH_IDENTITY_CONNECT_ENABLED=true`) — otherwise the section
   renders with zero rows and collapses to `null`. The smoke test below
   assumes the Telegram row is enabled.

---

## The flip

```bash
# Backend:
yc lockbox payload add --name qleex-prod-app-env --key IDENTITY_MANAGEMENT_ENABLED --text-value true
# Restart VMs sequentially, wait for /actuator/health green before each next.

# Frontend:
yc lockbox payload add --name qleex-web-prod-env --key NEXT_PUBLIC_IDENTITY_MANAGEMENT_ENABLED --text-value true
# Trigger Vercel/CI deploy.
```

---

## Post-flip smoke test

1. Open `/profile/security` as a real user with verified email AND phone
   AND no existing OAuth identities. See "Подключённые сервисы" section
   with three rows (Google / Apple / Telegram) all showing "Подключить".
2. Click "Подключить Google" → step-up modal → request OTP → enter →
   confirm → Google Identity Services button appears → tap it → select
   account → row updates with `g•••${last4}` + Disconnect button visible.
3. Verify alert email landed in old verified inbox: "Подключён новый
   способ входа: Google".
4. Click "Подключить Telegram" → step-up → deeplink opens in new tab →
   tap Start in TG → bot says "Telegram успешно привязан" → list polls
   for ~10s then shows `tg•••${last2}`.
5. Click Disconnect on Telegram → step-up → confirm prompt → row reverts
   to "Подключить".
6. Try to disconnect the last remaining identity (e.g. Google when
   email/phone/TG are the only others, and they're not disconnectable
   via this surface) — server should reject with `IDENTITY_LAST_REMAINING`
   → toast says "Нельзя удалить последний способ входа".
7. Open two tabs, click Disconnect on each simultaneously → exactly one
   succeeds; the other gets `CONCURRENT_MODIFICATION` (UI shows
   "параллельный запрос — повторите попытку").
8. Audit query:
   ```sql
   SELECT action, entity_id FROM audit_events WHERE actor_id = $userId
    ORDER BY created_at DESC LIMIT 20;
   ```
   Should show the full sequence with masked subs.

---

## Rollback

Flip `IDENTITY_MANAGEMENT_ENABLED=false` + rolling restart → controller
bean disappears → 404 on all routes → FE section hidden on next page
reload. Already-attached identities (UserAuthIdentity rows) remain in the
DB — they're not new schema. Users who already had Google attached can
still log in via the existing `/auth/google` LOGIN surface (separate
flag).

No data migration to revert. No DB-level state change.

If rollback is in response to a security incident:
1. Snapshot recent identity activity:
   ```sql
   COPY (SELECT * FROM audit_events
          WHERE action IN ('IDENTITY_CONNECTED', 'IDENTITY_DISCONNECTED',
                           'IDENTITY_CONNECT_REJECTED', 'SUSPICIOUS_IDENTITY_DISCONNECT_BURST')
            AND created_at > '<incident_start>')
     TO STDOUT WITH CSV HEADER;
   ```
2. Cross-reference with auth_oauth_staff_blocked counter to identify
   attempted staff hijack.

---

## Known caveats

- **Step-up required on EVERY mutation** (connect-nonce, connect/*,
  disconnect). Users must have a verified phone OR email to perform any
  mutation (no Telegram-only step-up channel yet — that's tracked for
  follow-up Stage 4.B).
- **Nonce single-use** — refreshing the Google/Apple picker page after
  the nonce expired = backend rejects with `IDENTITY_NONCE_INVALID`.
  Users retry by clicking Connect again (FE re-fetches a fresh nonce).
- **TG bot must be polling** — link-token created via `/connect/telegram`
  is consumed by bot's `/start link_<token>` handler. If the bot poller
  is down (`grep TelegramUpdatePoller logs`), tokens accumulate unused
  and TG connects silently fail. The hourly cleanup will reap expired
  rows but won't recover dead-bot scenarios.
- **CONCURRENT_MODIFICATION envelope** is shared across phone / email /
  identity surfaces (Stage 4 Step 3 reconciliation). FE consumers should
  add `CONCURRENT_MODIFICATION` to retry-friendly error set; legacy
  handling of `EMAIL_CHANGE_CONFLICT` is dead code (handler stopped
  emitting it after Step 3).
- **Disconnect EMAIL/PHONE rejected here** — `IDENTITY_USE_DEDICATED_SURFACE`.
  Use the change-email / change-phone flows (PhoneManagementController /
  EmailManagementController) which carry their own verification.
- **Staff cannot connect OR log in via OAuth/TG** (Stage 4 Step 2 +
  rejectIfStaff). Two-layer defence:
  - Connect-side: `IdentityManagementService.rejectIfStaff` →
    `IDENTITY_STAFF_BLOCKED`
  - Login-side: `AuthService.generateTokens` →
    `STAFF_OAUTH_LOGIN_BLOCKED` audit + generic 401

---

## OAuth-row re-enablement

When the 2026-05-27 product decision flips and Google + Apple should
appear again alongside Telegram:

1. **Code change — already done (2026-06-07).**
   `isOAuthIdentityConnectEnabled()` is now env-driven (no longer hardcoded
   `false`); no code edit needed to re-enable, just the env var in step 2.

   ```ts
   export function isOAuthIdentityConnectEnabled(): boolean {
     return process.env.NEXT_PUBLIC_OAUTH_IDENTITY_CONNECT_ENABLED === "true"
   }
   ```

2. **FE env** — set `NEXT_PUBLIC_OAUTH_IDENTITY_CONNECT_ENABLED=true`
   in `qleex-web/.env.production` (or staging first). Also confirm
   `NEXT_PUBLIC_GOOGLE_CLIENT_ID` and (if Apple Sign In enabled)
   the Apple Service ID are set — without them the buttons render
   the "не настроен" stub.

3. **Verify in browser** — open `/profile/security`, check that all
   three rows render under "Подключённые сервисы" and that the GIS
   + AppleID SDK scripts load in `<head>` (DevTools Network tab,
   filter `gsi/client` + `appleid.auth.js`). No CSP violations
   in Console.

4. **Smoke test the connect flow** — for Google AND Apple:
   - Click "Подключить" → SDK picker → step-up modal → OTP →
     mutation success → row repaints as "connected" with masked sub.
   - Disconnect → step-up → row reverts to "Подключить".

5. **Update memory + this runbook** — flip the "FE Hide Status"
   marker at the top of this runbook to "Active" and update
   `memory/identity-management-fe-hidden.md` to record the
   re-enablement date.

The backend gate `app.identity.management.enabled` does NOT need to
flip — it has remained ON throughout the hide period (Telegram path
needs the same controller). Re-enablement is FE-only.

---

## Telegram-row / Telegram-login re-enablement

> **STATUS: RE-ENABLED 2026-07-21.** The flag now defaults **ON** —
> `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED=true` in `qleex-web/.env.example` and as
> the `deploy-frontend.yml` build-arg fallback (repo **var** override, same
> shape as `NEXT_PUBLIC_CONTEXTUAL_HEADER`). At the same time Telegram was
> promoted from a 48px icon under the "или" divider to the **primary CTA** at
> the top of the auth identifier step, with email as the alternative below the
> divider. The procedure below is retained as the rollback/re-verify checklist.
> Rollback = repo var `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED=false` + rebuild;
> there is **no backend kill switch**.

`isTelegramAuthEnabled()` → `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED` (added
2026-06-07, default OFF; **default flipped to ON 2026-07-21**) is a **single FE
switch** that hides ALL of:

- the Telegram row in "Подключённые сервисы" (`ConnectedAccountsSection`);
- the "Войти через Telegram" button in the client auth modal (`AuthSheet` →
  `components/auth/steps/AuthIdentifierStep`);
- the "Открыть Telegram-бот" CTA on the home page (`HeroSection`).

It does **NOT** affect Telegram Mini App auto-auth (`loginTelegram` via
`initData`) — opening the app inside Telegram still signs the user in — nor
the Telegram notification channel.

To re-enable (FE-only, no code change needed):

1. **FE env** — set `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED=true` in the qleex-web
   env (staging first). Pair with `NEXT_PUBLIC_IDENTITY_MANAGEMENT_ENABLED=true`
   if you also want the settings section to render.
2. **Verify in browser** — open the auth modal (Telegram button visible
   outside Mini App), the home page authed (CTA visible), and
   `/profile/security` (Telegram row visible). No CSP violations.
3. **Backend** — `/auth/telegram*` and `/me/identities/connect/telegram` are
   already shipped; nothing to flip server-side.

```ts
export function isTelegramAuthEnabled(): boolean {
  return process.env.NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED === "true"
}
```

