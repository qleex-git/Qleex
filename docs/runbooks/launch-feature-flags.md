# Launch feature-flags — canonical set (2026-06)

The single source of truth for **which flags are ON/OFF at first prod launch**,
where each is set, and what external blocker (if any) gates it. Use this at
go-live **Step H** (flags are flipped last, on the running VM / at image build —
see `go-live-remaining-2026-06.md`).

## Two layers — both must agree
- **Backend** — runtime env from Lockbox `qleex-prod-app-env`
  (`e6q5n4f00s48k60j51ae`). Rendered into `.env.prod` by `bootstrap-vm.sh`.
  Change = new Lockbox version + `docker compose up -d --force-recreate backend`.
- **Frontend** — `NEXT_PUBLIC_*`, **build-time only**. Baked into the image by
  `qleex-web/.github/workflows/deploy-frontend.yml` from GitHub **secrets** →
  `build-args`. Change = set the GitHub secret **and** ensure the workflow
  passes it as a build-arg, then rebuild the image.

> **Drift check:** `GET https://qleex.com/api/runtime-config` reports the FE
> build's flag values; `GET https://api.qleex.com/actuator/info` reports the
> backend's. They MUST agree for any flag that has both a UX surface and a
> backend gate (phone-auth, payments, magic-link, telegram, identity).

## Launch values

| Flag | Backend env (Lockbox) | Frontend env | Launch | Gate / why |
|---|---|---|---|---|
| Magic-link sign-in | `MAGIC_LINK_ENABLED=true` | `NEXT_PUBLIC_MAGIC_LINK_ENABLED=true` | **ON** | Default ON 2026-06-02; needs live Postbox (Step E) |
| Phone-OTP auth | `PHONE_AUTH_ENABLED=true` | `NEXT_PUBLIC_PHONE_AUTH_ENABLED=true` | **ON** | 🔴 SMSC apikey invalid — fix before relying on SMS (`prod-sms-smsc-2026-06-07`) |
| Telegram web login + connect | — (BE `/auth/telegram*` always shipped) | `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED=true` (workflow default, repo **var** overrides) | **ON** | Flipped 2026-07-21, reversing the 2026-06-07 OFF decision: Telegram is now the **primary CTA** on the auth identifier step (`AuthIdentifierStep`), email is the alternative below the divider. Mini App auto-auth (initData) works regardless, and the CTA is suppressed inside the Mini App (`!isTMA`). **No backend kill switch exists** — the build-arg IS the switch, so rollback = set repo var `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED=false` + rebuild. Note the same flag also un-hides the "Открыть Telegram-бот" CTA on the home page and the Telegram row in "Подключённые сервисы" |
| Telegram Gateway (OTP) | `TG_GATEWAY_ENABLED=true` | — | ON | Token in Lockbox |
| Identity management (Connected accounts) | `IDENTITY_MANAGEMENT_ENABLED=false` | `NEXT_PUBLIC_IDENTITY_MANAGEMENT_ENABLED` unset | **OFF** | No connect surface needed at launch |
| Google/Apple OAuth rows | — | `NEXT_PUBLIC_OAUTH_IDENTITY_CONNECT_ENABLED` unset | **OFF** | RU-reachability of GIS/AppleID + product decision |
| Cloudflare Turnstile (OTP CAPTCHA) | `TURNSTILE_ENABLED=false` | `NEXT_PUBLIC_TURNSTILE_SITE_KEY` **unset** | **OFF** | 🔴 Both layers MUST agree. FE `turnstileRequired = Boolean(NEXT_PUBLIC_TURNSTILE_SITE_KEY)` — **baking the key forces the widget on**, and if it can't issue a token (e.g. site key not registered for qleex.com → hostname-mismatch) the OTP submit button is **permanently disabled**. BE `TurnstileService.verify` returns `true` when `enabled=false` (no token required). Flip on only after registering the key for qleex.com in Cloudflare AND OTP abuse appears |
| Phone management (add/change) | `PHONE_MANAGEMENT_ENABLED=false` | `NEXT_PUBLIC_PHONE_MANAGEMENT_ENABLED` unset | **OFF** | Post-launch |
| Payments (full product) | `PAYMENTS_ENABLED=false` | `NEXT_PUBLIC_PAYMENTS_ENABLED` unset | **OFF** | 🔴 Fiscalization / ИП — NOT a flag flip; Offline Settlement Mode |
| Full-card payment mode | `PAYMENT_FULL_CARD_ENABLED=false` | `NEXT_PUBLIC_FULL_CARD_ENABLED` unset | **OFF** | Depends on payments |
| Email campaigns (§11.5) | `EMAIL_CAMPAIGNS_ENABLED=false` | — | **OFF** | Post-launch (DPIA + warm-up) |
| Web push | `PUSH_ENABLED=false` / `PUSH_WEB_ENABLED=false` | — | **OFF** | Post-launch |
| SypexGeo (auto-city by IP) | `SYPEXGEO_ENABLED=false` | — | **OFF** | 🔴 Boot-crash without the binary — keep OFF until `install-sypexgeo.sh` runs on VM |
| Staff dual-control | `STAFF_DUAL_CONTROL_REQUIRED=false` | — | **OFF** | Needs ≥2 SUPER_ADMINs first (`staff-auth.md`) |
| Staff breach-check | `STAFF_BREACH_CHECK_ENABLED=false` | — | **OFF** | Enable post-soak |
| Staff login-risk alerts | `STAFF_LOGIN_RISK_ALERTS_ENABLED=false` | — | **OFF** | Enable post-soak |
| **WebAuthn (staff passkeys) boot-gate** | `WEBAUTHN_RP_ID=qleex.com` + `WEBAUTHN_ORIGINS=https://admin.qleex.com,https://support.qleex.com` | — | **REQUIRED** | 🔴 `WebAuthnStartupValidator` refuses to boot (prod) without these once the staff-auth image (V77–81) ships. `rp-id` immutable |

## 🔴 Action items uncovered during prep (do before/at build)

1. **FE build-args are incomplete.** `deploy-frontend.yml` only passes
   `NEXT_PUBLIC_MAGIC_LINK_ENABLED` as a build-arg. Any flag we want reflected
   in the FE build (notably **`NEXT_PUBLIC_PHONE_AUTH_ENABLED=true`**) must be
   (a) added to the workflow `build-args:` list and (b) set as a GitHub secret.
   Without this, phone-auth is ON in the backend but the **phone tab is hidden
   on the FE** (silent UX drift; `runtime-config.phoneAuthEnabled=false`).
   - Flags we deliberately keep OFF (oauth, identity, payments, full-card)
     need **no** build-arg — unset → `false` is the desired state.
   - ~~telegram~~ — no longer in that list. `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED`
     is now passed as a build-arg defaulting to `'true'` (repo **var**, same
     shape as `NEXT_PUBLIC_CONTEXTUAL_HEADER`), because unset → `false` is no
     longer the desired state.
2. **Add `WEBAUTHN_RP_ID` + `WEBAUTHN_ORIGINS` to Lockbox** before building/
   deploying any image that contains the staff-auth code (V77–81). Boot gate.
3. **Expose telegram/oauth in `/api/runtime-config`** — done (commit on
   qleex-web master) so the OFF state is verifiable post-deploy.

## Flip sequence (at go-live)
1. Backend: ensure the Lockbox values above are in `qleex-prod-app-env` before
   `bootstrap-vm.sh` (it renders `.env.prod` from Lockbox).
2. Frontend: ensure GitHub secrets + `deploy-frontend.yml` build-args cover the
   ON flags, then build the image (the build bakes them).
3. Post-deploy: verify with the two probes (drift check above).

## Not a flag (external blockers — cannot be flipped on)
- **Payments**: requires ИП registration + ФНС fiscalization. Stays Offline
  Settlement Mode until then.
- **Phone SMS delivery**: requires a valid SMSC.ru apikey + prod VM IP on the
  SMSC allowlist (`PHONE_AUTH_ENABLED=true` alone doesn't deliver SMS).
