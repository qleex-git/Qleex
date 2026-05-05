# Sentry project setup

**I-block**: I27-8
**Effort**: 30 min
**Pre-requisites**: company email, decision on org tier (free vs Team vs Business)
**Cost**: free up to 5k errors/mo + 50 replays + 100 spans/sec; Team starts at $26/mo per project (50k errors)

## Pre-flight

- [ ] Decide org name: `qleex` (subdomain `qleex.sentry.io`).
- [ ] PII scrubbing strategy: backend `SentryPiiScrubber` (already
      implemented as W11/W12 fix) + frontend `sentry-pii-scrubber.ts`
      (also W11/W12). Don't disable scrubbing in Sentry's UI — let
      our code be the authoritative scrubber.
- [ ] Source map strategy: upload via Sentry CLI in CI (already wired
      in `.github/workflows/frontend-ci.yml`).

## Walkthrough

### Step 1 — create org + projects

1. Open https://sentry.io → "Create new organization".
2. Org slug: `qleex`. Region: EU (closest to RU; data residency
   doesn't strictly matter since we PII-scrub upstream, but EU
   reduces cross-border-transfer paperwork).
3. Once inside the org → "Create Project".
4. Create THREE projects (don't share DSNs across surfaces — easier
   to triage):
   - `qleex-backend` (platform: Java)
   - `qleex-web` (platform: Next.js)
   - `qleex-web-edge` (platform: Next.js, separate for the edge
     runtime sentry config)

### Step 2 — capture DSNs

For each project: Settings → Client Keys (DSN) → copy the DSN.
Format: `https://<key>@o<orgid>.ingest.sentry.io/<projectid>`.

Save each DSN into Lockbox. **One DSN per project**.

### Step 3 — auth tokens for source-map upload

Sentry → Settings → Auth Tokens → Create New Token.
- Name: `qleex-ci-source-maps`
- Scopes: `project:releases`, `project:write` (for sourcemap upload).
- Save the token; can't be re-fetched.

### Step 4 — configure inbound filters

Sentry project → Settings → Inbound Filters → enable:
- Browser extensions (false-positive errors from extensions)
- Localhost (don't ingest dev-laptop errors)
- Web crawlers
- Filter common bot user-agents

This trims noise without affecting real prod data.

### Step 5 — alert rules

For `qleex-backend`:
- Default new-issue alert (already configured) → add Telegram
  integration:
  - Settings → Integrations → Search "Telegram" → Add.
  - Authorise via OAuth (Sentry's bot DMs you a code).
  - Map alerts to chat `#ops-warnings` (NOT critical — Sentry
    alerts on every new issue, which is too noisy for SEV1 paging).

For `qleex-web`:
- Same, but lower priority → `#ops-warnings` only.

Critical paging stays via Alertmanager (already wired to Telegram
critical chat with separate bot token).

### Step 6 — scrubbing config

Even though our code does the heavy PII scrubbing, configure
Sentry's UI scrubbing as a backstop:
- Settings → Security & Privacy → Data Scrubbing:
  - Enable "Mask all credit card numbers"
  - Enable "Mask all IP addresses"
- Custom rules → add patterns for common PII formats we might miss
  (RU phone `+7\d{10}`, email).

### Step 7 — release tagging

Frontend (qleex-web) sets release via `SENTRY_RELEASE` env at build
time, included in source-map upload. Backend doesn't tag releases by
default — opt-in via:

```yaml
# application-prod.yml
sentry:
  release: ${SENTRY_RELEASE:}
```

Set `SENTRY_RELEASE=qleex-backend@${SHORT_SHA}` in deploy CI.

## Map results to env vars

| Sentry field | `.env.prod` / Lockbox key |
|---|---|
| `qleex-backend` DSN | `SENTRY_DSN` (backend) |
| `qleex-web` DSN | `SENTRY_DSN_FRONTEND` (frontend client+server runtime) |
| `qleex-web-edge` DSN | `SENTRY_DSN_FRONTEND_EDGE` (frontend edge runtime) |
| Source-map auth token | `SENTRY_AUTH_TOKEN` (CI secret only — NOT prod env) |
| Org slug | `SENTRY_ORG=qleex` (CI secret) |
| Project slugs | `SENTRY_PROJECT_BACKEND=qleex-backend` etc. (CI) |

## Verification

```bash
# 1. Backend can reach Sentry
docker compose logs backend | grep -i "sentry"
# Expected: "io.sentry.Sentry initialized" and no auth errors.

# 2. Trigger a real event from the JVM. There is no dedicated
#    `/admin/sentry/test` endpoint — the easiest way to confirm
#    delivery is to make an admin request that intentionally throws
#    (e.g. force a 5xx by hitting a non-existent admin path while
#    authenticated as admin), then check the Sentry UI.
#
#    Or, exec into the container and capture a synthetic message:
docker compose exec backend sh -c \
  'curl -fsS http://localhost:8080/actuator/health > /dev/null && \
   echo "if Sentry is wired correctly the next ERROR-level log line surfaces in Sentry within 30s"'
# (Quickest path: trigger a known-noisy code path on staging first,
# verify the event arrives, then promote to prod.)

# 3. Frontend test event (browser console)
# Sentry.captureMessage("test event from prod browser console")

# 4. Source maps land
# After a deploy, check qleex-web project → Releases → latest →
# Source Maps tab shows the bundle's source map artefacts.
```

## Common pitfalls

- **Free-tier quota burn**: 5k errors/mo runs out fast on a noisy
  release. Don't ship without inbound-filter setup (Step 4).
- **Source-map missing**: stack traces show minified `.next/static/...`
  paths. Cause: `SENTRY_AUTH_TOKEN` missing in CI OR release tag
  mismatch between upload and runtime. Confirm
  `SENTRY_RELEASE=qleex-web@<sha>` matches what `Sentry.init({release})`
  sets at runtime.
- **PII leak**: Sentry's UI scrubbing is opt-in regex-based. Trust
  ours, but verify quarterly by checking real production events for
  phone/email patterns. If found → tighten `SentryPiiScrubber`.
- **Replays of admin sessions**: don't enable session replay for
  admin/support paths — they often display PII en masse. Set
  `replaysOnErrorSampleRate=0` for those routes.

## Rotation

DSN rotation: Settings → Client Keys → "Add new key" → swap in
Lockbox → restart → delete old key. No code change needed; DSN is
just an endpoint URL.

Auth-token rotation: 90-day hygiene OR upon staff turnover.

## See also

- Sentry SDK docs: https://docs.sentry.io/
- [`docs/runbooks/data-breach.md`](../runbooks/data-breach.md) — Sentry as evidence source during incidents
