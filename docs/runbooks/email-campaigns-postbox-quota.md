# Email Campaigns — Yandex Postbox Quota Check Procedure

**Owner:** ops (Kirill) — performed before each flag-on phase + before
each scale-up.
**When to run:**
- Before Phase D (staging dry-run).
- Before Phase E (prod canary).
- Before each Phase G scale-up tier (500 → 2 000 → 5 000 → 10 000).
- After any Postbox quota-increase request lands in YC console.
**Outcome:** confidence that the worker's `EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND`
is below Postbox's documented + actual quota with safety margin, AND that
`EMAIL_CAMPAIGNS_AUDIENCE_CAP` matches the per-account daily ceiling.

---

## Why this matters

The campaign worker is paced by a Guava `RateLimiter` reading
`app.email.campaigns.send-rate-per-second` (default `10`).
If that value is above Postbox's per-account QPS limit:

- Postbox returns `429 Too Many Requests` or `503 Service Unavailable`.
- `EmailCampaignBatchProcessor.recordFailedAttempt` increments
  `notification_email_campaign_send_total{result="retry"}` (transient
  failure → retried up to `max-attempts`).
- After retry exhaustion, `result="failed"` and the recipient is
  permanently marked `FAILED` — which counts toward auto-pause
  thresholds.
- Cascade: a quota-overshoot looks like a sender-reputation problem
  in Grafana, you waste an incident response cycle chasing the wrong
  symptom.

Below quota = sends drain at controlled rate, retry storm doesn't
happen, dashboards reflect actual deliverability.

---

## Step 1 — find current Postbox quotas in YC console

> Reflects YC Console layout as of 2026-05. UI items may rename;
> the path stays in the same area.

1. https://console.yandex.cloud → switch folder to `qleex-prod-folder`
   (or `qleex-staging-folder` for staging).
2. Sidebar → **Postbox** (under "Compute & developer tools" or
   "Serverless").
3. **Identity & Domains** tab → ensure `qleex.com` (or env-appropriate
   sender domain) shows status **Verified** with DKIM signed.
4. **Configuration sets** → confirm both:
   - `transactional-tracked` (PR-§7.x)
   - `transactional-untracked` (PR-§7.x)
   are `Active`.
5. **Service quotas** (or **Limits**, layout varies) → record:

| Quota | What it controls | How to find it |
|---|---|---|
| **Send rate per second** | Hard ceiling on outbound SMTP/API calls per account | YC console → Postbox → Limits → "Sending rate" |
| **Daily sending volume** | 24h rolling outbound cap | Same panel, "Daily messages" |
| **Bounce rate threshold** | Postbox-side auto-suspension if exceeded | "Reputation thresholds" |
| **Complaint rate threshold** | Same as above for spam complaints | "Reputation thresholds" |
| **Domain reputation** | Current standing (Good / Medium / Bad) | "Identity & Domains" → click qleex.com → "Reputation" |

Record values in this template (paste into Slack `#ops-watch` after each check):

```
== Postbox quota snapshot — env=<prod|staging>, date=<YYYY-MM-DD>, operator=<name> ==
sender domain:               qleex.com
DKIM status:                  Verified
send rate per second (cap):  <N>/s
daily sending volume (cap):  <M>/day
domain reputation:           <Good|Medium|Bad>
bounce rate observed (24h):  <X.X>%
complaint rate observed (24h): <Y.YY>%
```

---

## Step 2 — map quotas to Qleex tunables

| Qleex tunable | YC quota | Recommended formula |
|---|---|---|
| `EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND` | Postbox send-rate-per-second | `min(0.5 × Postbox-rate-cap, 50)` — never go above 50 even if Postbox allows more; the worker batches in 100-row chunks and 50 r/s already saturates a 100-batch per 2 s |
| `EMAIL_CAMPAIGNS_AUDIENCE_CAP` | Postbox daily-sending-volume | Set so that a single campaign cannot exceed 80 % of daily cap — leaves headroom for transactional email which shares the same Postbox account |
| `EMAIL_CAMPAIGNS_BOUNCE_PAUSE_PCT` | Postbox bounce threshold | Always strictly below Postbox's threshold. Default `2.0` is well under Postbox's typical `5.0` ceiling, but reduce to `1.5` if Postbox shows `3.0` |
| `EMAIL_CAMPAIGNS_COMPLAINT_PAUSE_PCT` | Postbox complaint threshold | Same — default `0.1`, never above Postbox's threshold minus 0.05 margin |

**Worked example.** Postbox shows: send-rate-cap 200/s, daily 100 000,
bounce 5 %, complaint 0.3 %.

- `EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND` → `min(0.5 × 200, 50) = 50`
- `EMAIL_CAMPAIGNS_AUDIENCE_CAP` → `0.8 × 100 000 = 80 000`, round
  down to `10 000` for v1 launch posture (much smaller; raise later
  per scale-up cadence)
- `EMAIL_CAMPAIGNS_BOUNCE_PAUSE_PCT` → `2.0` (already below 5 %)
- `EMAIL_CAMPAIGNS_COMPLAINT_PAUSE_PCT` → `0.1` (already below 0.3 %)

If any current setting violates the formula, update it before the
upcoming phase. Apply via `tofu apply` for the env (preferred — values
end up in Lockbox) or as an `.env` override on the VM for one-off
testing.

---

## Step 3 — apply the new value

### Permanent (recommended): via Terraform → Lockbox

These env vars are NOT yet Terraform-managed in `secrets.tf` — they
are simple non-secret tunables. Add them to `application-prod.yml`
defaults OR set them in `.env.prod` on the VM. There's no Lockbox
entry for tunables; Lockbox is for secrets only.

To bake a new default into source-controlled config:

```bash
# Edit application-prod.yml or application-staging.yml
# Bump the default:
#   campaigns:
#     send-rate-per-second: ${EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND:50}
# Commit, push, deploy via the standard CI/CD.
```

### Hot-patch: env-var override on the VM

```bash
ssh ubuntu@<prod-vm>
sudo -i
# Edit /opt/qleex/.env.prod  (or whatever env-file docker-compose reads)
# Append:
#   EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND=50
# Reload the backend:
cd /opt/qleex
sudo docker compose -f docker-compose.prod.yml up -d --force-recreate backend
sudo docker compose -f docker-compose.prod.yml logs -f --tail=200 backend
```

Prod actuator exposure is `health,info,metrics,prometheus,flyway` only
(see `application-prod.yml`), so `/actuator/configprops` and
`/actuator/env` are NOT available — don't try them. Verification of the
applied value is done at first-campaign-send time by watching the
Prometheus rate of `notification_email_campaign_send_total{result="sent"}`
in Grafana → "Send outcomes" panel: it should plateau at the configured
`EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND` value (within ±1 ops/s; the Guava
RateLimiter is a token-bucket so steady-state ≈ configured rate).

Then re-record in Slack:

```
== Postbox quota snapshot updated — env=prod, date=<YYYY-MM-DD>, operator=<name> ==
EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND: 10 → 50 (Postbox cap 200/s, applied 0.5× rule)
campaign next scheduled: <campaign-name> at <scheduled-at>
```

---

## Step 4 — verify with a 100-recipient probe (Phase D / E)

A quota check is only proven by an actual send. Smoke procedure:

1. Have a 100-row test campaign ready (internal addresses only).
2. Tail Postbox console → Configuration sets →
   `transactional-untracked` → Metrics → Real-time.
3. Schedule the campaign.
4. Watch:
   - Postbox throughput should hit the configured rate within 1-2 s and
     hold steady.
   - Grafana `qleex-email-campaigns` → "Send outcomes" → `result=sent`
     rate should equal `EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND`.
   - `result=retry` should be 0. Any retries here = the rate is too
     high or the network path to Postbox has a transient issue.
   - `result=failed` should be 0 (probe is internal addresses, no
     bounces).
5. If all OK, continue with the larger campaign. If retries appear,
   halve the rate and re-probe.

---

## Step 5 — request a quota increase (if needed)

Postbox quotas can be raised via YC support ticket:

1. https://console.yandex.cloud → Support → Submit ticket.
2. Service: **Postbox**.
3. Subject: "Quota increase request — qleex.com — send rate".
4. Body template:

```
Cloud: qleex-prod-cloud (b1g...) — values in
~/.claude/projects/.../memory/infra-state-2026-05-06.md  for reference.
Folder: qleex-prod-folder
Postbox identity: qleex.com (Verified, DKIM signed).

Current send rate per second: <current>/s
Requested: <target>/s

Justification:
We operate a marketing platform (qleex.com — beauty-master booking).
We are launching tier-by-tier marketing campaigns (≤500 / ≤2000 /
≤5000 / ≤10000 recipients) with strict 38-ФЗ opt-in consent gate,
content-review process, and auto-pause thresholds well below Postbox
defaults. Current bounce rate over the past 30 days: <X.X>%
(threshold: 5%). Current complaint rate: <Y.YY>% (threshold: 0.3%).

Without the rate increase, a 10000-recipient campaign at <current>/s
takes <minutes>, which collides with our transactional email QPS for
booking notifications.
```

5. Response time: typically 1-3 business days. Plan around it.

---

## Step 6 — what to do if Postbox 429s mid-campaign

The runbook for this is `email-campaigns-bounce-storm.md` — Postbox 429
events route through the same observability surface as bounce/complaint
spikes, and the response is similar:

1. Inspect `notification_email_campaign_send_total{result="retry"}`
   in Grafana — a sustained > 0.5/s value means rate limit hits.
2. `POST /api/v1/admin/email-campaigns/{id}/pause` the running campaign.
3. Halve `EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND` (hot-patch per Step 3).
4. `/resume` after the next scheduler tick.
5. Re-check quota (Step 1) — Postbox may have temporarily throttled
   reputation-wise.

---

## Reference: Postbox documentation

- Yandex Cloud Postbox docs: https://yandex.cloud/docs/postbox/
- Quotas page (under Concepts → Limits): https://yandex.cloud/docs/postbox/concepts/limits
- Sender reputation: https://yandex.cloud/docs/postbox/concepts/reputation
- Configuration sets: https://yandex.cloud/docs/postbox/concepts/configuration-set

---

## What this runbook does NOT cover

- **First-time Postbox provisioning** → `infra/terraform/environments/<env>/postbox.tf`
  + `infra/terraform/modules/postbox/`.
- **First-time Postbox provisioning steps + sesv2 CLI flow** →
  `docs/ops-checklists/postbox.md` (existing checklist).
- **Postbox webhook signature debugging** — read
  `src/main/kotlin/com/qleex/notifications/transport/postbox/PostboxWebhookSignatureVerifier.kt`
  + run `./gradlew test --tests "*PostboxWebhook*"` for repro patterns;
  no dedicated runbook yet.
- **DKIM / SPF / DMARC DNS setup** → handled at sender-domain
  verification time; covered in the initial Postbox apply.

---

## Related

- `email-campaigns-flag-on-checklist.md` — references this runbook in
  Phase A and at each scale-up.
- `email-campaigns-bounce-storm.md` — response procedure for the
  429/reputation symptoms.
- `email-campaigns-flag-on-progress.md` — Phase tracker. Item #6 (this
  runbook) is referenced from the consolidated needs-Kirill list.

---

## Changelog

| Date | Changes |
|---|---|
| 2026-05-17 | Initial publication. |
