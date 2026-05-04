# Google Analytics 4

**I-block**: I27-14
**Effort**: ~15 min
**Pre-requisites**: Google account
**Cost**: free (GA4 standard)

## Pre-flight

- [ ] Decide on consent integration — GA4 is gated by our
      `ConsentProvider` (analytics scope). User must opt in via
      cookie banner before any GA4 hit fires. Already implemented;
      no extra work here, but verify nothing reverted.
- [ ] Decide GTM (Google Tag Manager) yes/no. **Default: NO** —
      direct gtag.js is simpler, less surface area, and easier
      to PII-audit. GTM is great when many tags need management;
      we have only one (GA4).

## Walkthrough

1. https://analytics.google.com → "Admin" gear → "Create Account".
2. Account name: `Qleex` (org-level).
3. Property name: `qleex.com prod` → time zone `Europe/Moscow` →
   currency RUB.
4. Property → Data Streams → "Add stream" → Web → URL `https://qleex.com`,
   Stream name "qleex.com web".
5. Copy the **Measurement ID** (format `G-XXXXXXXXXX`).
6. Optional: in stream settings disable "Granular location and
   device data" — extra safety vs. PII regulatory risk.
7. Optional: in property settings → Data Settings → Data Retention
   → set to **2 months** (default 14 — too long for our PII posture).

## Map results to env vars

| GA4 cabinet | Where |
|---|---|
| Measurement ID `G-XXXXXXXXXX` | `NEXT_PUBLIC_GA4_ID` (qleex-web build env, baked) |

Frontend (qleex-web `app/layout.tsx`) already wires `gtag.js`
when this env is set + consent given.

## Verification

```bash
# 1. Site loads with GA4 script (only after consent grant!)
# Browser → qleex.com → DevTools Network → grant consent banner →
# look for requests to https://www.google-analytics.com/g/collect

# 2. Real-time reports
# GA4 → Reports → Realtime — your own browser session shows up
# within ~30s of granting consent.

# 3. NO data sent before consent
# Before clicking "Принять": no requests to google-analytics.com
# nor googletagmanager.com. If there are, the consent gating regressed.
```

## Common pitfalls

- **Pre-consent leak**: GA4 fires before user clicks consent →
  152-ФЗ + GDPR violation. Test in incognito on every release —
  Network tab must be empty of analytics calls before consent click.
- **PII in event params**: don't pass user IDs / phone / email as
  GA4 event params. We only pass anonymised dimensions (host
  context, page name). Audit `useAnalytics` hook.
- **Quota throttling**: GA4 has a 10M-event/month free cap; well
  beyond our scale. Move along.
- **Old UA renamed to GA4**: don't migrate UA tracking IDs (legacy
  Universal Analytics is sunset). Always create fresh GA4
  property.

## Rotation

GA4 Measurement ID isn't a secret — it's public (visible in
DevTools). No rotation needed unless property is wrong (then
delete property + create new). Auth tokens for the GA4 Admin API
(if you ever automate analytics queries) DO rotate per Google's
API token policy — not currently in use.

## See also

- [`docs/runbooks/data-breach.md`](../runbooks/data-breach.md) — analytics leak procedure
- GA4 docs: https://support.google.com/analytics
