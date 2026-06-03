# Runbook — Two-stage registration (split-consent flow)

> Audience: ops, on-call, future Claude sessions touching auth.
> Related plan: `~/.claude/plans/crystalline-enchanting-eich.md` Rev 2.
> Audit doc: `docs/audits/auth-consent-redesign-2026-05-23.md`.

## What is this flow

Before this change, every login showed 5 legal-acceptance checkboxes on the
identifier screen — annoying for returning users, against 152-ФЗ best practice
(repeat consent has no legal weight if the V25 audit chain already has the
original).

After this change, the auth-verify call branches:

- **Existing user** → `result: "authenticated"` + tokens → straight to home.
- **New user with bundled `registrationData`** (legacy clients) → same as before
  → user created via `findOrCreateUserWithLegalGate` → tokens.
- **New user without `registrationData`** (new clients, `app.auth.split-consent.enabled=true`)
  → `result: "registration_pending"` + opaque pending token → frontend shows
  consent screen → client POSTs `/auth/registration/complete` with legal bundle
  + marketing opt-in → tokens.

## Feature flags

| Flag | Default | Purpose |
|---|---|---|
| Backend: `app.auth.split-consent.enabled` | `false` | When true, verify methods may issue pending tokens. When false, only the legacy strict path runs (BusinessRuleException on missing legalContext). |
| Frontend: `NEXT_PUBLIC_SPLIT_CONSENT_ENABLED` | `false` | When true, the frontend stops bundling `registrationData` on verify and renders the new consent step on `result: "registration_pending"`. When false, legacy bundled-checkbox UI is shown. |

**Rollout sequence per plan**:
1. Stage A: both flags ON in staging, 7d soak.
2. Stage B: backend flag ON in prod, frontend flag OFF — legacy path keeps working.
3. Stage C: frontend flag ramped 10% → 50% → 100% in prod over 7d.
4. Stage D (+30d): remove both flags from code.

**Rollback at any stage** = flip the relevant flag back to false. No code revert
required. DB rollback (V62 drop via `db/migration-rollback/V62_rollback.sql`)
only relevant at Stage 0/A while data is staging-only.

## How to flip the backend flag (no redeploy)

The flag is read at every verify call from `AuthSplitConsentProperties`. To flip
without redeploy, push the env var to Lockbox and restart the pod:

```bash
# Set the secret (Windows-side ops; example syntax).
yc lockbox payload add-entry --secret-name qleex-prod-app-env \
  --key APP_AUTH_SPLIT_CONSENT_ENABLED --value true

# SSH to prod VM and force-recreate the backend container.
ssh ubuntu@111.88.244.183 \
  'sudo /opt/qleex/deploy/scripts/fetch-secrets.sh --env prod && \
   sudo docker compose -f /opt/qleex/docker-compose.prod.yml up -d --force-recreate backend'
```

Verify the change via `/actuator/info` or by trying a login without
`registrationData` — should now return `result: "registration_pending"`.

## How to flip the frontend flag

`NEXT_PUBLIC_SPLIT_CONSENT_ENABLED` is baked at build time in Next.js. Flipping
requires a redeploy of qleex-web. The release-please workflow handles this.

For ramped rollout, deploy with the flag ON but use middleware/cookie split for
the 10%/50%/100% buckets — see qleex-web runbook for cohort-control.

## Operational queries

### Live count of unconsumed pending tokens

```sql
SELECT provider, COUNT(*) AS live_pending
FROM registration_pending_tokens
WHERE consumed_at IS NULL AND expires_at > now()
GROUP BY provider;
```

A value > ~100 sustained warrants investigation — likely abandonment spike
(UX problem) or attack (token-generation flood; should be rate-limited by
Turnstile + per-IP throttle).

### Cleanup-scheduler health

```sql
SELECT MAX(created_at) AS most_recent_pending
FROM registration_pending_tokens
WHERE consumed_at IS NULL;

-- Expected: scheduler runs hourly at minute 7, deletes anything `expires_at < now`.
-- If most_recent_pending is more than ~70min old, scheduler is stuck.
```

Check Grafana panel `auth.registration.pending.expired{scope=scheduler}` —
the rate counter increments hourly even when count is 0 (liveness signal).

### Runaway pending-rows — manual purge

```sql
-- Dry-run first: how many would be affected?
SELECT COUNT(*) FROM registration_pending_tokens
WHERE expires_at < now() AND consumed_at IS NULL;

-- Actual purge (hard delete — minimisation principle 152-ФЗ).
DELETE FROM registration_pending_tokens
WHERE expires_at < now() AND consumed_at IS NULL;
```

If scheduler is stuck for >2h and table size becomes a concern, run the manual
purge then audit why the scheduler hung (lock-leasing failure? VM out of
memory?).

### Funnel — request → verify → pending → consent → complete

Grafana panel `auth.registration.funnel` should show monotonically decreasing
volumes. If `pending_issued > consent_shown` ratio drops sharply (more pending
issued than consent screens rendered), frontend isn't catching the
`result: "registration_pending"` branch — likely a FE feature-flag
misconfiguration or a JSON-parsing regression.

## Audit-chain hole — recovery

V25 hash chain integrity should hold automatically: all `REGISTRATION_PENDING_*`
audit rows write inside the same `@Transactional` that consumes the OTP and
issues the pending token. If a chain-integrity check ever flags a hole at one
of these actions:

1. Stop new auth traffic temporarily (flip backend flag to `false` and
   announce the maintenance window — legacy strict path still works).
2. Use the existing `AuditHashVerifier` tool to identify the exact `seq_num`
   where the chain breaks.
3. Cross-reference with `registration_pending_tokens` rows around that
   timestamp — if a row exists without its `_ISSUED` audit, the transaction
   was partially committed (extremely rare; would indicate database
   corruption).
4. Engage DBA. The chain itself can be rebuilt (re-hash from a known-good
   point), but only by DPO sign-off because it touches 152-ФЗ-retention rows.

## Alerts

Configured in `deploy/monitoring/prometheus/rules/auth-consent.yml` (TODO —
add when Stage A staging soak begins):

| Severity | Rule | Trigger |
|---|---|---|
| **Critical** | `RegistrationPendingRunaway` | `registration_pending_tokens` row count > 100k |
| **Warning** | `RegistrationPendingCleanupStuck` | `auth.registration.pending.expired{scope=scheduler}` rate = 0 for > 2h |
| **Warning** | `ConsentAbandonmentHigh` | `auth.consent.step.abandoned{...}` / `auth.consent.step.shown{...}` > 0.3 over 1h |

## Carve-outs / known limitations (PR-1)

- **Telegram deeplink** (`POST /auth/telegram/verify`) is on the legacy strict
  path. Pending-token coordination with the deeplink session state machine
  (`telegram_login_sessions.status` + chat-ID linking) requires either a JSONB
  `provider_metadata` column on `registration_pending_tokens` carrying
  sessionToken + chatId, or a side-table that `completePendingRegistration`
  looks up after user creation. Deferred to PR-1b. Frontend MUST keep
  bundling `registrationData` for the Telegram deeplink flow specifically.
- **OAuth (Google/Apple)** is wired to the pending-token flow but the providers
  themselves are gated off in prod (`app.auth.oauth.{google,apple}.enabled=false`)
  — live verification deferred until the providers go live.

## Related runbooks

- `docs/audits/auth-consent-redesign-2026-05-23.md` — Phase 0 legal audit doc
- `docs/legal/dpia-*.md` — DPIA delta added per Phase 0 §3
- `docs/runbooks/email-engine-cutover.md` — pattern for flag-driven rollout
- `~/.claude/rules/common/email-templating.md` — invariants this work
  intentionally does NOT touch

## When to delete this runbook

After Stage D removes both flags + the legacy `findOrCreateUserWithLegalGate`
direct-call path. The cleanup-scheduler still runs forever (per
`feedback_no_gate_retention`) — keep the §"Operational queries" section as
a permanent ops reference even after flags are gone.
