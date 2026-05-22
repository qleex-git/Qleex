# Sentry init verification (Wave 6 F1+F9 prerequisite)

Captured 2026-05-21.

## Status: ALL 3 INIT FILES PRESENT

```
qleex-web/sentry.client.config.ts   — 1843 bytes, exists since 2026-05-11
qleex-web/sentry.server.config.ts   — 1163 bytes
qleex-web/sentry.edge.config.ts     — 738 bytes
```

## SDK version

`@sentry/nextjs: ^10.40.0` in package.json.

## DSN configuration

All 3 init files read `process.env.NEXT_PUBLIC_SENTRY_DSN`:
```
sentry.client.config.ts:18:  dsn: process.env.NEXT_PUBLIC_SENTRY_DSN,
sentry.client.config.ts:19:  enabled: !!process.env.NEXT_PUBLIC_SENTRY_DSN,
sentry.server.config.ts:17:  dsn: process.env.NEXT_PUBLIC_SENTRY_DSN,
sentry.server.config.ts:18:  enabled: !!process.env.NEXT_PUBLIC_SENTRY_DSN,
sentry.edge.config.ts:10:  dsn: process.env.NEXT_PUBLIC_SENTRY_DSN,
sentry.edge.config.ts:11:  enabled: !!process.env.NEXT_PUBLIC_SENTRY_DSN,
```

`.env.example` declares the variable: `# NEXT_PUBLIC_SENTRY_DSN=`

## DSN region (NOT yet documented)

`NEXT_PUBLIC_SENTRY_DSN` value is in Lockbox (per `secrets-storage-and-rotation.md`), not visible from Mac. Cannot determine region (US ingest endpoint `o*.ingest.sentry.io` vs EU `o*.ingest.de.sentry.io` vs self-hosted) without checking actual DSN string.

**Backlog item:** verify Sentry region from prod Lockbox value. If US — flag RU ingestion reliability risk; consider EU or self-hosted GlitchTip. **Out of scope for this audit fix sweep**, but documented for follow-up.

## Wave 6 plan adjustment

F1 / F9 fixes — **no new init files required**. Just add `Sentry.captureException(error, { extra: info })` calls in:
- `src/components/layout/Providers.tsx:44` — `.catch()` block
- `src/components/shared/ErrorBoundary.tsx:28-34` — `componentDidCatch`
- `src/app/error.tsx:10-12` — `useEffect`

Import: `import * as Sentry from '@sentry/nextjs'`.

CI smoke test idea: throw test error in Storybook or a hidden `/debug/sentry` route, assert HTTP request to DSN. Out of scope this wave; backlog.
