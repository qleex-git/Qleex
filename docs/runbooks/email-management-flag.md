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
   the row with the highest `installed_rank` must have `version='49'` (or
   later) and `success=true`.
2. **`app.unsubscribe.secret` is non-blank in prod.**
   `EmailManagementService.init` throws `IllegalStateException` on startup if
   the flag is ON and the secret is blank — boot fails before health is
   reachable. Verify the value is in Lockbox `qleex-prod-app-env` under key
   `UNSUBSCRIBE_HMAC_SECRET` (or whichever key the VM mounts).
3. **`/actuator/health/email` green for ≥24 h pre-flip.** Detail keys to
   confirm: `postboxAccessKey=set`, `postboxSecretKey=set`,
   `postboxWebhookSecret=set`, `fromAddress=noreply@qleex.com`,
   `suppressionRepo=reachable`. When you flip the flag the indicator will
   also start asserting `managementSecret=ok` — pre-flip-time it reports
   `managementEnabled=false` and skips that check.
4. **Synthetic canary green for ≥24 h.** Tail
   `email_canary_send_total{result="success"}` in Grafana (Prometheus
   exposition of the Micrometer counter `email.canary.send`). Non-zero, no
   failure spikes. If `EmailCanaryScheduler` is not yet enabled in prod,
   set `app.email.canary.enabled=true` + `app.email.canary.recipient=...`
   in Lockbox first (separate, lighter flip).
5. **Suppression-list snapshot taken.** `pg_dump --table=email_suppressions
   --data-only` to the cold-backup S3 bucket, dated. Lets us rebuild after a
   webhook-side regression in the first 24 h of management traffic.
6. **152-ФЗ wiring confirmed.** Stage 3 review closure (commit `<next>`)
   added `pending_email_changes` rows to:
   - `DataExportCollector` — subject can access their full email-change
     history via `GET /me/data-export` (ст. 14)
   - `AccountDeletionService.finalizeOne` — PII is purged on account
     erasure via `pendingEmailChangeRepository.deleteAllByUserId(userId)`
     (ст. 21 §1; `ON DELETE CASCADE` doesn't fire because the user row is
     soft-deleted with `status=DELETED`)

   Verify by enumerating recently-deleted accounts:
   <!-- WARNING: output contains internal user UUIDs. Do not paste the
        result into shared issue trackers, Slack channels, or incident
        tickets — internal IDs are reversible to PII via DB lookup. -->
   ```sql
   SELECT u.id, count(p.*) AS leftover
     FROM users u LEFT JOIN pending_email_changes p ON p.user_id = u.id
    WHERE u.status = 'DELETED'
      AND u.deletion_finalized_at > now() - interval '7 days'
    GROUP BY u.id HAVING count(p.*) > 0;
   ```
   Must return zero rows. Any leftover row means the deletion pipeline did
   not fire `deleteAllByUserId` — investigate before flipping.

---

## Flip — production

The flag is env-var-driven; no code change, no redeploy. Production env-var
storage is Yandex Lockbox secret `qleex-prod-app-env` (Terraform-managed shell,
operator-populated payload — see `infra/terraform/environments/prod/main.tf`).
The canonical CLI pattern matches the established `geo-rollback.md` runbook.

```bash
# 1. Add a new Lockbox version with EMAIL_MANAGEMENT_ENABLED=true.
#    `version add` merges with the current payload — list the full key-set
#    if the deploy tooling does NOT auto-merge (check infra/README before
#    flipping the first time).
yc lockbox version add --secret-name qleex-prod-app-env \
    --payload '[{"key":"EMAIL_MANAGEMENT_ENABLED","text_value":"true"}]'

# 2. Propagate by restarting the backend. The flag is read at startup; a
#    rolling restart is preferred when multi-node — requests landing
#    mid-rollout on an old node still return 404 until that node recycles.
ssh deploy@qleex.com 'sudo systemctl restart qleex-backend'
```

---

## Verify (≤5 min after flip)

```bash
# 1. /actuator/health/email still UP and now reports managementSecret=ok.
curl -sS https://qleex.com/actuator/health/email | jq .

# 2. Endpoints register — a 404 here means the flag flip didn't take.
#    401 / 400 is success: controller is up, auth/validation rejected the
#    smoke call.
curl -isS -X POST https://qleex.com/api/v1/app/me/email/add \
  -H 'Content-Type: application/json' \
  -d '{"email":"smoke-test@qleex.com"}' | head -1

# Expected: HTTP/1.1 401 (or 400 / 405 depending on filter order) — NOT 404.

# 3. Confirm bean wiring in the live JVM.
ssh deploy@qleex.com \
  'sudo journalctl -u qleex-backend --since "5 minutes ago" \
     | grep -E "EmailManagementController|management\.enabled"'
```

---

## Rollback

Single env-var flip, no data migration to reverse. In-flight
`pending_email_changes` rows reach terminal state (`finalized_at` /
`reverted_at` / `revoked_at`) on the daily reaper schedule — no manual cleanup
required for a flag flip back to false.

```bash
# 1. Flip the flag.
yc lockbox version add --secret-name qleex-prod-app-env \
    --payload '[{"key":"EMAIL_MANAGEMENT_ENABLED","text_value":"false"}]'

# 2. Restart.
ssh deploy@qleex.com 'sudo systemctl restart qleex-backend'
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

Watch for ≥24 h. PR-11 added per-action counters and dedicated alerts —
the runbook below now references them as the primary signal.

| Signal | What it measures | Threshold | Source |
|---|---|---|---|
| `email_management_action_total{action,result}` rate | Per-action success / rejected / tampered / error breakdown | `result=error` rate < 0.05/s sustained 10m → alert `EmailManagementHighErrorRate` | Prometheus (from `email.management.action` in `EmailManagementService`, PR-11) |
| `email_management_action_total{result="rejected"}` rate | UX-friction signal (cooldowns, taken, OTP failures, expired revert) | < 1/s sustained 10m → alert `EmailManagementRejectedSpike` (info) | Prometheus |
| `email_management_action_total{result="tampered"}` rate | HMAC-forged / malformed revert tokens — split out from rejected so attacker-probing volume is visible separately from stale-link clicks | < 0.1/s sustained 10m → alert `EmailRevertTamperingSpike` (warning) | Prometheus |
| `notification_email_suppression_added_total` 1h increase | Suppression-list growth — reputation event canary | < 50 in any 1h window → alert `EmailSuppressionGrowthSpike` (warning, plan §10.4) | Prometheus (from `notification.email.suppression.added` in `EmailSuppressionService`) |
| `notification_email_template_total{template="email-add-verify",status="ok"}` | Successful OTP send for add-email | matches add rate within delivery latency | Prometheus (from `notification.email.template` in `YandexPostboxEmailProvider`) |
| `notification_email_template_total{template="email-add-verify",status="failure"}` | Failed OTP send (transport error) | < 5 % of total | Prometheus |
| `email_render_error_total{template="email-add-verify"}` rate | Rendering pipeline broken (i18n key gap, MJML re-compile drift) | = 0 | Prometheus (from `email.render.error` in `LifecycleEmailService`) |
| `notification_email_webhook_total{result="processed",type="Bounce"}` rate | Bounce ingest rate — if it spikes, the new add-email volume hit a bad recipient pool | no sustained ≥2× baseline | Prometheus (from `notification.email.webhook` in `PostboxWebhookController`) |
| `email_canary_send_total{result="failure"}` | Synthetic end-to-end signal stays green | = 0 | Prometheus (from `email.canary.send` in `EmailCanaryScheduler`) |
| Active `pending_email_changes` row count | In-flight changes — sanity check; absurd growth = abuse or bug | `SELECT COUNT(*) FROM pending_email_changes WHERE finalized_at IS NULL AND reverted_at IS NULL AND revoked_at IS NULL;` < 100 in first 24 h | Postgres |
| `delivery_id` log correlation | render → send → webhook trace closes cleanly | no orphan render-without-send entries | Loki |

Alert rules are defined in
`deploy/monitoring/prometheus/rules/business.yml` under the
`business-email-management` group.

If any of the above breaches, follow the rollback above and open an incident.
