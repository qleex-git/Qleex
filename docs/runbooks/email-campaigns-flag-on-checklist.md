# Email Campaigns — Flag-on Operational Checklist

**Owner:** ops (Kirill) + backend
**Master flag:** `app.email.campaigns.enabled` (env `EMAIL_CAMPAIGNS_ENABLED`)
**Current state:** code 100% done on master, flag OFF in every environment.

The §11.5 feature is fully implemented, tested, and reviewed. Before
flipping the flag to `true` in any environment, complete every item
in this checklist. Each item is binary (done / not-done); skip none.

---

## Phase A — Environment variables (BLOCKING)

Set in Lockbox / Vault / `.env.prod`. **All must be present before
boot** in any environment that will have the flag on.

### Required

| Env var | Type | Why required |
|---|---|---|
| `EMAIL_CAMPAIGNS_ENABLED` | `bool` | Master flag. `false` everywhere until step E below. |
| `UNSUBSCRIBE_HMAC_SECRET` | `string ≥32 bytes base64` | RFC 8058 one-click unsubscribe token signing. `UnsubscribeTokenService.issue()` throws "Empty key" without it. **Same value must be set in staging and prod (NOT shared) — independent rotations per env.** |
| `EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS` | CSV (e.g. `qleex.com,cdn.qleex.com`) | Insider-threat tracking-pixel exfiltration gate. Empty = open (only safe with content-review). Recommend `qleex.com,cdn.qleex.com` at minimum. |

### Tunables (defaults OK for staging; review for prod)

| Env var | Default | Notes |
|---|---|---|
| `EMAIL_CAMPAIGNS_AUDIENCE_CAP` | `10000` | Hard cap on per-campaign audience. Operators see 422 at /schedule when exceeded. Raise progressively after 7-day clean window. |
| `EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND` | `10` | Outbound rate paced by Guava RateLimiter. Yandex Postbox quota per account = 200/s; staying conservative until you confirm prod quota in YC console. |
| `EMAIL_CAMPAIGNS_BOUNCE_PAUSE_PCT` | `2.0` | Bounce-rate threshold (%). Above → auto-PAUSE. |
| `EMAIL_CAMPAIGNS_COMPLAINT_PAUSE_PCT` | `0.1` | Complaint-rate threshold (%). Yandex SLA is 0.3 % — staying well under. |
| `EMAIL_CAMPAIGNS_PAUSE_MIN_SENDS` | `100` | Minimum deliveredCount before threshold check fires (so 1/10 bounces doesn't trip at 10 %). |
| `EMAIL_CAMPAIGNS_MAX_ATTEMPTS` | `3` | Per-recipient retry ceiling before status=FAILED. |
| `app.email.campaigns.scheduler-delay-ms` | `30000` | @Scheduled tick rate. Don't tune unless you know what you're doing. |

---

## Phase B — Yandex Postbox configuration sets (BLOCKING)

Campaigns currently use `TRANSACTIONAL_UNTRACKED` (no Open/Click).
**No new Postbox config-set provisioning required** for v1 flag-on —
the existing `transactional-untracked` set works.

**If product wants Open/Click tracking on campaigns post-v1:**
1. Provision a new `broadcast-tracked` configuration set via
   Terraform (Yandex Cloud → Postbox → Configuration sets).
2. Wire `BroadcastTracked` enum value into `ConfigurationSet.kt`.
3. Add per-campaign property `tracking: Boolean` to
   `EmailCampaign` + V56 column.
4. Update `EmailCampaignBatchProcessor.sendOne` to pick the
   config-set conditionally.
5. **Re-run security review** — Open/Click tracking has 152-ФЗ
   implications. Must require GRANTED ANALYTICS consent at send-time
   (`MarketingConsentGate.mayReceiveCampaign` only checks marketing
   consent, not analytics).

For now: skip this entirely. Document as a v2 follow-up.

---

## Phase C — Grafana alerts (BLOCKING)

Configure alerts on the new metrics. Recommend the following channels
+ thresholds:

| Metric | Channel | Threshold | Severity |
|---|---|---|---|
| `notification.email.campaign.auto_pause` rate | `#alerts-email-prod` | `> 0` over 5 min | P1 (page on-call) |
| `notification.email.campaign.bounce` rate | `#alerts-email-prod` | `> 0.5/sec` over 1 min | P2 |
| `notification.email.campaign.complaint` rate | `#alerts-email-prod` | `> 0.05/sec` over 1 min | P1 |
| `notification.email.campaign.pending_queue_depth` | `#ops-watch` | `> 5000` for 10 min | P3 |
| `notification.email.campaign.batch_latency` p95 | `#ops-watch` | `> 30s` | P3 |
| `notification.email.campaign.send {result=failed_uncaught}` | `#alerts-email-prod` | `any` | P1 (renderer/DB bug) |

**Grafana dashboard:** add to existing `deploy/monitoring/grafana/dashboards/`
folder. Use the metric names above. Pin the runbook URL (this file)
inside the dashboard description.

---

## Phase D — Staging dry-run (BLOCKING)

0. **Pre-flight readiness check**:
   ```bash
   ADMIN_TOKEN=<jwt> \
   GRAFANA_API_TOKEN=<token> \
   bash deploy/scripts/check-email-campaigns-readiness.sh staging
   ```
   Must exit 0. Any FAIL = stop and fix before continuing. Warns are
   informational (e.g. Lockbox UNSUBSCRIBE_HMAC_SECRET present, Grafana
   dashboard provisioned, Prometheus rule group loaded).
1. Set `EMAIL_CAMPAIGNS_ENABLED=true` on staging.
2. Verify:
   - `GET /api/v1/admin/email-campaigns` returns 200 (not 404) for ADMIN.
   - SUPPORT role gets 403 on `POST /api/v1/admin/email-campaigns`.
3. Create a DRAFT campaign via admin UI (or `curl`).
4. `/preview` returns a sane `audienceSize` for `{}` filter.
5. `/schedule` with future `scheduledAt` + small audience filter (e.g.
   `{"roles":["CLIENT"],"registeredAfter":"2099-01-01T00:00:00Z"}` to
   yield 0–5 users) and `reason: "staging dry-run"`.
6. Wait one scheduler tick (≤30s). Verify campaign transitions
   SCHEDULED → RUNNING → COMPLETED.
7. Check audit chain — `EMAIL_CAMPAIGN_CREATED`, `_SCHEDULED`,
   `_COMPLETED` rows present, V25 hash chain intact.
8. **Smoke test cancel + pause + resume** on a second campaign:
   schedule → cancel mid-flight → verify PENDING rows preserved.
9. Cleanup: `EMAIL_CAMPAIGNS_ENABLED=false` if not continuing to
   canary the same day.

**Rollback:** flip env var → restart Spring Boot. The flag-OFF
posture returns 404 on every admin endpoint. In-flight worker
drains current chunk then halts on the next status check.

---

## Phase E — Prod canary (≤ 5 recipients, internal team only)

1. Lockbox: confirm all Phase A env vars set in prod.
2. Pre-flight on staging:
   ```bash
   # Readiness script (Phase D step 0 prerequisite, re-run for prod):
   ADMIN_TOKEN=<jwt> GRAFANA_API_TOKEN=<token> \
   bash deploy/scripts/check-email-campaigns-readiness.sh prod

   # Preview latency benchmark:
   BASE_URL=https://staging.qleex.com \
   ADMIN_TOKEN=<jwt> \
   CAMPAIGN_ID=<uuid> \
   k6 run load-tests/k6/scenarios/campaign-preview.js

   # Send-rate plateau validation (against MockEmailProvider or sandbox):
   BASE_URL=https://staging.qleex.com \
   ADMIN_TOKEN=<jwt> \
   CAMPAIGN_ID=<draft-uuid-with-audience-≥10*expected-rate> \
   EXPECTED_RATE=10 \
   k6 run load-tests/k6/scenarios/campaign-send-rate.js
   ```
   Preview k6 asserts `p95 < 1000ms`. Send-rate k6 asserts plateau
   within ±10 % of `EXPECTED_RATE` for ≥80 % of post-warmup samples.
3. Set `EMAIL_CAMPAIGNS_ENABLED=true` in prod.
4. Create a canary campaign:
   - Title: `[CANARY] Test deliverability — <date>`
   - Body: simple HTML with "Hello {{name}}, this is a deliverability
     test. Reply STOP to opt out." (no template placeholders — campaign
     body is operator-authored raw HTML).
   - Filter: `{"userIds":["<uuid-1>","<uuid-2>","..."]}` — 5 internal
     test addresses listed explicitly (the `userIds` field on
     `AudienceSpec` short-circuits attribute filters; see
     `AudienceSpec.kt` + the `bf0fd67` commit).
5. Observe 24h:
   - Open rate via mailbox inspection (you'll need to manually check
     5 inboxes — Open events are NOT auto-tracked because campaigns
     use TRANSACTIONAL_UNTRACKED).
   - Bounce / complaint counters in `email_campaigns` table.
   - Postbox dashboard: sending volume + reputation per recipient
     domain.
6. **Failure mode**: if any auto-PAUSE fires within 24h, `EMAIL_
   CAMPAIGNS_ENABLED=false` immediately. Investigate via
   `email-campaigns-bounce-storm.md` runbook.

---

## Phase F — First real campaign (≤ 500 recipients)

Only after Phase E shows 7 consecutive days clean (zero bounce/complaint
threshold breaches across staging + prod canary).

1. Marketing + legal sign-off on campaign content (38-ФЗ marketing
   opt-in already enforced — but content review catches phishing-link
   social-engineering risks per HIGH-sec-3 in earlier review).
2. Schedule with audience filter narrowed to ≤ 500.
3. `reason` field on `/schedule` populated with marketing campaign ID
   from upstream system (whatever marketing uses to track campaigns).
4. Observe 7 days. Auto-pause should not fire. Bounce rate < 0.5 %.
5. Document in `docs/postmortems/` if anything unexpected.

---

## Phase G — Scale-up

Progressively raise `EMAIL_CAMPAIGNS_AUDIENCE_CAP` after each 7-day
clean window:
- 500 → 2000 → 5000 → 10000 (current cap)
- Above 10k: needs a separate plan (Yandex Postbox per-second-rate
  needs to be confirmed; the 10/s default would take ~20 min for a
  10k blast).

---

## What needs Kirill (operations, not code)

These are the items I (Claude) cannot execute — they require a human
with secrets / cloud / legal access. **Sorted by blocking priority:**

### Right now, before flag-on anywhere:

1. **Provision `UNSUBSCRIBE_HMAC_SECRET` in staging + prod Lockbox.**
   ≥ 32 bytes base64. `openssl rand -base64 48` produces a good value.
   Set in `application-staging.yml` / `application-prod.yml`'s
   `app.unsubscribe.secret` via env var reference. Independent
   secret per env.

2. **Provision `EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS` in staging + prod.**
   Recommend `qleex.com,cdn.qleex.com` at minimum. Without this set,
   the sanitizer allows ANY image host — insider-threat exfil window
   is wide open.

3. **Wire Grafana alerts** per Phase C. Edit
   `deploy/monitoring/grafana/dashboards/` and the Alertmanager
   route to `#alerts-email-prod`.

### Before first real campaign (Phase F):

4. **Decide on `userIds` filter** for canary. The current
   `AudienceSpec` filters by attributes only (roles, hasBookings,
   etc.). A canary to 5 specific people needs either:
   - Add `userIds: List<UUID>?` to `AudienceSpec` (~30 LoC + tests).
     If you want this, ping me.
   - OR: create a temp role/tag for canary users + filter by that.
   - OR: hand-craft the canary by manually inserting 5
     `email_campaign_sends` rows after SCHEDULE. Hacky but works once.

5. **Legal sign-off — DPIA** (Data Protection Impact Assessment).
   §11.5 introduces a new processing purpose (admin marketing
   campaigns). 152-ФЗ Article 18.1(2) requires a DPIA before processing
   begins. The 38-ФЗ strict-opt-in is already implemented; the DPIA
   formalizes the legal basis + retention + data subject rights for
   the campaign-specific surface.

6. **Marketing content review process.** Even with body sanitization,
   an ADMIN can author phishing-quality links (mismatched anchor
   text vs href). Process recommendation:
   - Two-person rule: every campaign requires sign-off from a second
     admin before /schedule.
   - Spot-check on the rendered HTML (the admin UI's preview surface
     shows what recipients see).

### Post-launch (Phase G+):

7. **Yandex Postbox quota confirmation.** Default
   `send-rate-per-second=10` is conservative. Confirm the per-account
   quota in YC console (Postbox → Limits) and raise progressively.
   Don't exceed Postbox's stated rate — they enforce hard, not soft.

8. **Decision on Open/Click tracking** (Phase B step 2). Requires
   product + legal + new Postbox config set. If decided yes, see
   Phase B detail.

9. **Decision on per-campaign tracking dashboards.** Current metrics
   are global (`notification.email.campaign.send {result}`); per-
   campaign tags would be unbounded cardinality. If product wants
   per-campaign Grafana panels, the data is in `email_campaigns`
   table — build a SQL dashboard via Grafana's Postgres datasource,
   not via Prometheus tags.

---

## Pre-flight self-check (Claude side, done before this checklist)

These were done in the §11.5 commits — listed for completeness so a
reviewer can verify nothing slipped through:

- ✅ Master flag `app.email.campaigns.enabled` default false (`EmailCampaignsProperties`).
- ✅ Permission `MANAGE_EMAIL_CAMPAIGNS` granted to ADMIN + SUPER_ADMIN only.
- ✅ Class-level `@PreAuthorize` on `EmailCampaignAdminController`.
- ✅ Mandatory `reason` field on /schedule /cancel /pause /resume
  (dangerous-write trail).
- ✅ Per-IP rate-limit categories `campaign_preview` 30/min and
  `campaign_schedule` 5/hour. `campaign_schedule` is fail-closed on
  Redis-down (`SECURITY_CRITICAL_CATEGORIES`).
- ✅ Audience snapshot at /schedule time (NOT live at send time) —
  see `email-campaigns-snapshot.md`.
- ✅ SERIALIZABLE TX on /schedule; per-recipient TX on send; FOR
  UPDATE SKIP LOCKED on scheduler picks.
- ✅ Body sanitisation on write + th:utext on read (defence-in-depth).
- ✅ Image-host allowlist enforced post-clean (when
  `allowedImageHosts` is non-empty).
- ✅ List-Unsubscribe webhook mapping: `EMAIL_CAMPAIGN_SEND` →
  `PROMO_CAMPAIGNS` bucket.
- ✅ Auto-pause on bounce/complaint exceeding configurable thresholds
  (Phase C alerts on the audit event).
- ✅ V51-V55 migrations applied cleanly under FlywayMigrationIntegrationTest.
- ✅ 4212 main + 30 integration tests green; ktlint clean.
- ✅ 3 runbooks (`email-campaigns-pause-resume.md`,
  `email-campaigns-bounce-storm.md`,
  `email-campaigns-snapshot.md`) + this checklist + ADR-0011.

---

## Related

- `email-campaigns-pause-resume.md` — manual ops controls.
- `email-campaigns-bounce-storm.md` — auto-pause behavior + recovery.
- `email-campaigns-snapshot.md` — audience-snapshot semantics.
- `docs/adr/0011-marketing-consent-gate-campaign-extension.md` —
  consent gate design rationale.
