# Email-Management Flag — Phase 0 Enable Runbook

**Owner:** backend (notifications module) + ops
**Default state:** OFF (master `application.yml` default)
**Effective state:** ON in `e2e` profile, ON in `staging` profile, OFF in `prod` until the flip below.
**Removal trigger:** ≥30 days of green SLOs in prod with the flag ON AND every
phone-only user has either bound an email or been notified per Phase 1 of the
email-system plan (§14.2). At that point the flag becomes load-bearing only as
an emergency kill-switch.

---

## Purpose

`app.email.management.enabled` (env `EMAIL_MANAGEMENT_ENABLED`) gates the entire
email-management surface — `POST/GET /api/v1/app/me/email/...` plus the public
`/api/v1/public/email/revert` endpoints. `EmailManagementController` registers
via `@ConditionalOnProperty` against this flag; when OFF the controller bean
is absent and every endpoint returns **404 Not Found**.

This is **Phase 0** of the email-system rollout (`docs/plans/email-system.md`
§14.2). Phase 0 only ships the backend endpoints — the frontend modal, banner,
and revert-confirm page land in Phase 1. With Phase 0 active a user can:

- Add a fresh email to their account via `/me/email/add` + `/me/email/verify-add`.
- Change an existing verified email via `/me/email/change-request` +
  `/me/email/change-confirm` (step-up auth required).
- Click the revert link in the alert sent to the OLD inbox within 24 h to roll
  back the change.

`required-for-booking` and `required-for-payment` flags remain OFF — Phase 0
adds the *surface*, not the gate.

---

## Pre-flip checklist (BLOCKING)

1. **V49 migration applied in prod.** Confirm via
   `select max(installed_rank), max(version) from flyway_schema_history;` —
   the latest `installed_rank` row must be the V49 (or later) entry with
   `success = true`.
2. **Postbox `app.email.management.enabled=true` requires
   `app.unsubscribe.secret` to be non-blank.** `EmailManagementService.init`
   throws on startup if the secret is missing. Verify via
   `/actuator/health/email` (the indicator surfaces `managementSecret: ok`
   when management is enabled and the secret is set; `MISSING_REQUIRED`
   otherwise — boot fails before health is reachable in that case).
3. **`/actuator/health/email` green for ≥24 h pre-flip.**
   `email.postboxAccessKey=set`, `email.postboxSecretKey=set`,
   `email.postboxWebhookSecret=set`, `email.fromAddress=noreply@qleex.com`,
   `email.suppressionRepo=reachable`.
4. **Synthetic canary green for ≥24 h.** Tail
   `email_canary_send_total{result="success"}` in Grafana — non-zero, no
   failure spikes. If `EmailCanaryScheduler` is not yet enabled in prod,
   set `app.email.canary.enabled=true` + `app.email.canary.recipient=...`
   first (separate, lighter flip — see deployment env).
5. **Suppression-list snapshot taken.** `pg_dump --table=email_suppressions
   --data-only` to S3, dated. Lets us rebuild after a webhook-side regression
   in the first 24 h of management traffic.

---

## Flip — production

The flag is env-var-driven; no code change, no redeploy. Production env-var
storage is Yandex Lockbox + secret-mounted into the VM systemd unit / container
env. Path: `~/.claude/projects/-Users-kirill-Documents-projects-Qleex/memory/infra-state-2026-05-06.md` for the operator
quick-reference (cloud / folder / VM IP).

```bash
# Step 1 — write the new value into Lockbox (or your secret store).
yc lockbox payload add \
  --secret-name qleex-app-prod \
  --payload '[{"key":"EMAIL_MANAGEMENT_ENABLED","text_value":"true"}]'

# Step 2 — propagate by restarting the backend service.
# systemd:
ssh prod-vm 'sudo systemctl restart qleex'
# OR docker-compose:
ssh prod-vm 'cd /opt/qleex && docker compose up -d --force-recreate backend'
```

A rolling restart is preferred when multi-node — the flag is read at startup;
a request landing mid-rollout on an old node still returns 404 until that node
recycles.

---

## Verify (≤5 min after flip)

```bash
# 1. Endpoints return 401/400, not 404.
#    A 404 here means the controller did NOT register — flag still OFF on this node.
curl -sS -X POST https://qleex.com/api/v1/app/me/email/add \
  -H 'Authorization: Bearer <test-user-jwt>' \
  -H 'Content-Type: application/json' \
  -d '{"email":"smoke-test@qleex.com"}' | jq .

# Expected: 200 (real send) OR 400 (validation) OR 401 (auth) — NOT 404.

# 2. /actuator/health/email still UP.
curl -sS https://qleex.com/actuator/health/email | jq .

# 3. Confirm bean wiring.
ssh prod-vm 'docker compose logs backend | grep -i "EmailManagementController\|management.enabled"'
```

---

## Rollback

Single env-var flip, no data migration to reverse. In-flight
`pending_email_changes` rows reach terminal state (`finalized_at` /
`reverted_at` / `revoked_at`) on the daily reaper schedule — no manual cleanup
required for a flag flip back to false.

```bash
# Step 1 — flip the flag.
yc lockbox payload add \
  --secret-name qleex-app-prod \
  --payload '[{"key":"EMAIL_MANAGEMENT_ENABLED","text_value":"false"}]'

# Step 2 — restart.
ssh prod-vm 'sudo systemctl restart qleex'
```

After rollback:
- Existing pending rows STAY in the DB and finalize on their own schedule.
  Users with an in-flight change cannot click the revert link (controller 404)
  — they simply keep the new email. This is acceptable for a kill-switch
  scenario; document any user complaints under the incident.
- Suppression-list state is untouched (managed separately by the webhook
  pipeline, not gated by this flag).

---

## What this flag does NOT gate

- `EmailHealthIndicator` always runs (cheap config check; we want
  misconfiguration visible regardless of flag state).
- `EmailCanaryScheduler` is gated by its own flag (`app.email.canary.enabled`).
- `LifecycleEmailService.sendEmailAddVerify` and siblings are reachable from
  anywhere — they're the transport layer. The flag only gates the *user-facing
  controller* that calls them. Background jobs writing email-add-verify mail
  (none exist today) would still send if invoked.
- Existing email transport for transactional sends (booking confirmations,
  OTP login, etc.) is independent — gated by `app.email.feature.enabled-categories`.

---

## Monitoring after flip

Watch for ≥24 h:

| Signal | Threshold | Source |
|---|---|---|
| `email_management_action_total{action=add,result=failure}` rate | < 5 % | Prometheus |
| `email_send_total{template=email-add-verify,result=success}` ≠ 0 | non-zero within 1 h | Prometheus |
| Postbox bounce rate (`email_bounce_rate`) | ≤ 0.5 % rolling 1h | Grafana |
| `pending_email_changes` row count | < 100 in first 24 h | Postgres |
| `delivery_id` correlation green in logs | no orphan render → no send | Loki |

If any of the above breaches, follow the rollback above and open an incident.
