# Cloudflare Turnstile

**I-block**: I27-7
**Effort**: 15 min
**Pre-requisites**: Cloudflare account (free tier sufficient — Turnstile is free even without other CF products), `qleex.com` ownership confirmed
**Cost**: free (1M solves/month included)

Bot-detection challenge. Activated AFTER prod launch (env flag
`TURNSTILE_ENABLED=false` by default) so we can dial it on if/when
abuse appears on OTP endpoints.

## Pre-flight

- [ ] Decide widget mode: "managed" (Cloudflare picks) vs "non-interactive"
      (always invisible) vs "interactive" (always shows checkbox).
      Default: **managed** — invisible to humans, challenges bots.
- [ ] List of hostnames to whitelist:
      `qleex.com`, `master.qleex.com`, `admin.qleex.com`,
      `staging.qleex.com` (if testing on staging too).

## Walkthrough

1. Open https://dash.cloudflare.com → Turnstile → "Add site".
2. Site name: `qleex` (internal label).
3. Hostnames: enter all from pre-flight, one per line.
4. Widget mode: **Managed**.
5. Pre-clearance: **No** (we don't need cross-site cookie clearance).
6. "Save and add".
7. Cloudflare displays:
   - **Site Key** (public, embeds in frontend)
   - **Secret Key** (server-side, validates token)
8. Save both. Site Key goes to `qleex-web` env at build time;
   Secret Key goes to Lockbox.

## Map results to env vars

| Cloudflare field | Where |
|---|---|
| Site Key | `NEXT_PUBLIC_TURNSTILE_SITE_KEY` (qleex-web build env, baked) |
| Secret Key | `TURNSTILE_SECRET_KEY` (Lockbox `qleex-prod-app-env`) |
| (toggle) | `TURNSTILE_ENABLED=true` (Lockbox; default false at launch) |

## Verification

```bash
# 1. Validation API reachable
curl -fsS -X POST https://challenges.cloudflare.com/turnstile/v0/siteverify \
  -d "secret=$TURNSTILE_SECRET_KEY&response=fake-token"
# Expected: {"success":false,"error-codes":["invalid-input-response"]}
# (success=false is correct for fake token; we just verified connectivity.)

# 2. Frontend with widget
# Open https://qleex.com/auth in browser — Turnstile widget renders
# (invisible by default; visible briefly on slow networks).

# 3. Backend rejects bad token. The captcha header is `X-Turnstile-Token`
#    (read by AuthController). Failed verification → BusinessRuleException
#    → HTTP 409 with body `{"success":false,"error":"BUSINESS_RULE",
#    "message":"Проверка CAPTCHA не пройдена"}`. There is no specific
#    `TURNSTILE_*` error code — verify by status + message.
curl -i -X POST https://api.qleex.com/api/v1/auth/phone/request \
  -H "Content-Type: application/json" \
  -H "X-Turnstile-Token: invalid" \
  -d '{"phone":"+79991234567"}'
# Expected: HTTP/1.1 409, message "Проверка CAPTCHA не пройдена".
```

## Common pitfalls

- **Hostname mismatch**: widget on `staging.qleex.com` won't validate
  if staging hostname not in the whitelist. Symptom: widget renders
  but `success=false` with `invalid-input-secret-key`. Fix: add the
  hostname.
- **Secret Key in frontend**: never bundle the Secret Key into
  `qleex-web`. Search the build output (`grep -r "0x" .next/`) before
  every prod deploy.
- **Turnstile down**: occasional Cloudflare hiccups → all OTP requests
  blocked. Mitigation: backend has graceful-degrade flag — if
  `TURNSTILE_ENABLED=false`, validation is bypassed. Toggle off, ride
  out the outage, toggle back on.

## Rotation

90-day hygiene OR after suspected key compromise:
1. Cloudflare dash → Turnstile → site → "Rotate secret key".
2. Update Lockbox `TURNSTILE_SECRET_KEY` → fetch + restart backend.
3. Old key invalidates immediately (no grace window — Turnstile is
   stateless).

## See also

- [`docs/runbooks/payments-failing.md`](../runbooks/payments-failing.md) — auth-flow degradation handling
- Cloudflare docs: https://developers.cloudflare.com/turnstile/
