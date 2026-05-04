# DaData — address autocomplete

**I-block**: I27-13
**Effort**: ~15 min
**Pre-requisites**: company email
**Cost**: free up to 10k requests/day; "Standard" 990 ₽/mo for 100k/day

Powers the address-suggestion UX in master-profile + booking-create.
**Frontend-only** — backend has no DaData client. Token lives in
qleex-web environment, fetched via the `/api/dadata` Next.js route
(server-side proxy hardened W7.4).

## Pre-flight

- [ ] Decide tier: free is enough for first month; upgrade on quota
      hits (Sentry-tracked).
- [ ] Email at `qleex.com` (preferred) so account-recovery doesn't
      route through founder personal email.

## Walkthrough

1. https://dadata.ru → "Регистрация" → fill юрлицо details.
2. Confirm email.
3. Cabinet → "API" → "Создать ключ" → copy API token.
4. Cabinet → "Настройки" → IP allowlist → add the qleex-web prod
   server's outbound IP (Vercel/Yandex VM — depends on hosting).
   This blocks token-leak abuse.

## Map results to env vars

| DaData cabinet | qleex-web env |
|---|---|
| API token | `DADATA_TOKEN` (server-side, NOT NEXT_PUBLIC_) |

The frontend's `/api/dadata` proxy reads `DADATA_TOKEN` server-side
and forwards (already implemented + tested W7.4 + audit-fix
2026-05-01).

## Verification

```bash
# 1. Direct API call
curl -fsS -X POST "https://suggestions.dadata.ru/suggestions/api/4_1/rs/suggest/address" \
  -H "Authorization: Token $DADATA_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"query":"Москва, Тверская"}'
# Expected: JSON list of address suggestions.

# 2. Frontend proxy (browser DevTools → Network)
# Type "Тверская" in any address field → should see /api/dadata POST → 200.

# 3. Ensure not leaked to client
# Search built JS for the token:
grep -r "Token " qleex-web/.next/static/ 2>/dev/null | head -5
# Expected: 0 hits (token stays server-side).
```

## Common pitfalls

- **Quota burn during testing**: Storybook + e2e + dev work all
  hit DaData. Add `DADATA_TOKEN` only to prod env; dev/staging can
  fall back to empty (route returns empty array gracefully —
  hardened W7.4).
- **IP allowlist forgotten**: token works locally but fails in prod
  (403). Verify the outbound IP and add to allowlist.
- **Russian-only addresses**: DaData covers RU+CIS only. If we ever
  expand to non-CIS markets, swap in a separate provider per region
  (Google Places etc.) — don't try to make DaData do it.

## Rotation

90-day hygiene. Cabinet → API → "Заблокировать" old → "Создать новый"
→ Lockbox/env swap.

## See also

- DaData API: https://dadata.ru/api/
- W7.4 hardening commit: `f55e881` (`getToken()` lazy + missing-token WARN)
