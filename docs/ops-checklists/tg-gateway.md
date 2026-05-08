# Telegram Gateway — primary OTP delivery

**I-block**: I27-10
**Effort**: ~30 min
**Pre-requisites**: Telegram account (the one that owns @QleexBot is fine), business email at `qleex.com`
**Cost**: pre-paid; ~$0.01-0.03 per delivered OTP (cheaper than SMS, no operator fees, instant)

Telegram Gateway is Telegram's **official, separate-from-bots**
service for sending one-time codes via the Telegram app. Different
API from Bot API; different token; different quotas.

## Pre-flight

- [ ] Have a working Telegram account.
- [ ] `qleex.com` Privacy Policy live (Gateway reviewers check the
      URL).

## Walkthrough

1. Open https://gateway.telegram.org → "Sign in via Telegram".
2. Authorise the OAuth flow.
3. Cabinet → "API tokens" → "Generate new token". Save it
   immediately.
4. **Top up balance**: minimum $10. Card payment via Stripe inside
   the cabinet OR cryptocurrency (TON).
5. Configure caller ID:
   - Sender display: `Qleex` (text shown to user when they receive
     the code).
   - URL: `https://qleex.com`.
6. (Optional but recommended) IP allowlist for backend → cabinet →
   API tokens → "Restrict by IP" → add the prod VM's outbound IP.

## Map results to env vars

| Gateway cabinet | `.env.prod` / Lockbox |
|---|---|
| API token | `TG_GATEWAY_TOKEN` |
| (toggle) | `TG_GATEWAY_ENABLED=true` |

## Verification

```bash
# 1. Live OTP via Gateway (your own Telegram phone number)
curl -fsS -H "Authorization: Bearer $TG_GATEWAY_TOKEN" \
  -X POST "https://gatewayapi.telegram.org/sendVerificationMessage" \
  -d "phone_number=+79991234567" \
  -d "code=123456" \
  -d "ttl=300"
# Expected: {"ok":true,"result":{...}}

# 2. Backend integration
# Trigger phone OTP from a real Telegram-using account →
# notification arrives in Telegram within ~5 seconds (NOT SMS).
```

## Common pitfalls

- **User isn't on Telegram**: Gateway returns `USER_NOT_FOUND` —
  backend's `PhoneCodeDelivery` falls back to smsc.ru. Ensure SMS
  is configured BEFORE relying on Gateway as primary.
- **Token leak**: Gateway tokens have wider scope than bot tokens
  (can send to any phone number paying-account-funded). Treat as
  highest-sensitivity. Lockbox-only.
- **Balance drops to 0**: silent failures (HTTP 402). Auto-fund or
  alert on `otp_delivery_fallback_total` rate spike (Alertmanager
  rule lives in `deploy/monitoring/prometheus/rules/business.yml`,
  not `system.yml`).
- **Confusion with Bot API**: Telegram Gateway is NOT the same as
  `api.telegram.org/bot<token>`. Different host
  (`gatewayapi.telegram.org`), different token, different docs. The
  bot tokens from BotFather (Batch 2) work ONLY with Bot API.

## Rotation

90-day hygiene per `docs/secrets-rotation.md`. Cabinet → "Revoke"
old token → "Generate new" → Lockbox swap → backend restart.

## See also

- [`botfather-bots.md`](botfather-bots.md) (different API)
- [`smsc-ru-account.md`](smsc-ru-account.md) (fallback path)
- Gateway docs: https://core.telegram.org/gateway/api
