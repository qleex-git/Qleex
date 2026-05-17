# Email Campaigns — Flag-on Progress Tracker

**Status:** in progress (started 2026-05-17)
**Owner:** ops (Kirill) + backend (Claude)
**Tracks:** the per-task progress through
[`email-campaigns-flag-on-checklist.md`](email-campaigns-flag-on-checklist.md).

This is a **living doc** updated as each task completes. The static
checklist is the procedure; this doc is the journey. Records:
- ✅ done — what landed + commit ref
- ⏳ in-progress — current state + blocker
- ❌ todo — not started
- 🟦 needs-Kirill — explicit human action required (cloud / legal / marketing)

When flag-on is complete and observed for 7+ days clean, archive this
file under `docs/postmortems/email-campaigns-launch.md`.

---

## Phase A — Env vars (BLOCKING)

### A.1 — `UNSUBSCRIBE_HMAC_SECRET` ✅ done 2026-05-17 (`cbaf531`)

**Code-side complete.** Everything wired:
- `infra/terraform/environments/staging/secrets.tf` — `random_password
  "unsubscribe_hmac_secret"` resource + entry in `app_env` Lockbox
  bundle. Auto-generated on next `tofu apply`.
- `deploy/scripts/gen-secrets.sh` — `--only UNSUBSCRIBE_HMAC_SECRET`
  generates a 48-byte base64 value.
- `docs/secrets-rotation.md` — inventory row + per-secret playbook
  ("UNSUBSCRIBE_HMAC_SECRET — таинт + рестарт"). Grace: up to 30 days
  (= unsubscribe link TTL).
- `docs/env.prod.example` + `docs/env.staging.example` — documented.
- `application.yml` — `${UNSUBSCRIBE_HMAC_SECRET:}` reference (already
  there pre-§11.5).

🟦 **Needs Kirill:**

| Env | Action | When |
|---|---|---|
| Staging | `cd infra/terraform/environments/staging && tofu apply` — secret auto-generated + pushed to Lockbox `qleex-staging-app-env`. | Next staging apply (whenever). |
| Prod | Generate via `bash deploy/scripts/gen-secrets.sh --only UNSUBSCRIBE_HMAC_SECRET` → `yc lockbox payload add-entry --secret-name qleex-prod-app-env --key UNSUBSCRIBE_HMAC_SECRET --value <48-byte-base64>` → `ssh ubuntu@<prod-vm>` → `sudo /opt/qleex/deploy/scripts/fetch-secrets.sh --env prod` → `sudo docker compose -f /opt/qleex/docker-compose.prod.yml up -d --force-recreate backend`. | Before Phase D staging dry-run (because campaigns-OFF doesn't need it, but campaigns-ON does — and email-management ALREADY needs it). |

⚠️ `gen-secrets.sh` uses `declare -A` (bash 4+); macOS default bash 3.2
can't run it. Use a Linux VM, CI, or `brew install bash` + run
`/opt/homebrew/bin/bash deploy/scripts/gen-secrets.sh ...`.

### A.2 — `EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS` ✅ done 2026-05-17 (`cbaf531`)

**Fail-closed defaults baked into profile YMLs**, so even if Kirill
forgets to set the env var, production starts with a safe value.

- `application-prod.yml` — `${EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS:qleex.com,cdn.qleex.com}`
- `application-staging.yml` — `${EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS:qleex.com,cdn.qleex.com,staging.qleex.com}`
- Base `application.yml` keeps empty (allow-any) for unit-test convenience.

🟦 **Needs Kirill:** Nothing immediately. If you later want to allow
an external CDN (e.g. partner image hosting), set
`EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS=qleex.com,cdn.qleex.com,partner.com`
in `.env.prod` or via `yc lockbox payload add-entry`.

### A.3 — Other `EMAIL_CAMPAIGNS_*` tunables ❌ todo

The env.prod.example documents all 7 tunables (audience-cap, send-rate-
per-second, bounce/complaint pause thresholds, pause-min-sends,
pause-window-min, max-attempts) but they're all OPTIONAL with sane
defaults. Default behaviour:
- `EMAIL_CAMPAIGNS_ENABLED=false` (master flag OFF)
- `audience-cap=10000`, `send-rate-per-second=10`
- `bounce-pause-pct=2.0`, `complaint-pause-pct=0.1`
- `pause-min-sends=100`, `pause-window-min=5`, `max-attempts=3`

🟦 **Needs Kirill** (only when ready to enable flag):
1. Flip `EMAIL_CAMPAIGNS_ENABLED=true` in target env.
2. Optionally tune `send-rate-per-second` after Postbox quota check
   (Phase 6 in this file).
3. Optionally tune `pause-window-min` (0 disables sliding window —
   keep 5 for default reactive auto-pause).

---

## Phase B — Yandex Postbox config sets ❌ todo (deferred to v2)

Campaigns currently use `TRANSACTIONAL_UNTRACKED` (no Open/Click).
A dedicated `broadcast-tracked` set is a v2 follow-up — see
[`email-campaigns-flag-on-checklist.md` Phase B](email-campaigns-flag-on-checklist.md).

🟦 **Needs Kirill:** Decide post-launch whether marketing wants
Open/Click tracking. If yes:
- Provision new config set via Terraform.
- Re-run security review (analytics consent gate).
- New V56 column on `email_campaigns` for per-campaign tracking flag.

---

## Phase C — Grafana + Alertmanager ✅ done 2026-05-17 (`b5ce214`)

**Code-side complete.**

- `deploy/monitoring/grafana/dashboards/email-campaigns.json` — 7
  panels: send outcomes (per-result rate), pending queue gauge,
  auto-pause rate (red threshold at any value > 0), bounce + complaint
  rate, batch latency p50/p95/p99, scheduler tick outcomes, consent
  gate decisions. Linked to the bounce-storm + pause-resume runbooks.
- `deploy/monitoring/prometheus/rules/email-campaigns.yml` — 6 alerts:
  - **critical (page on-call)**: `EmailCampaignAutoPauseFired`,
    `EmailCampaignFailedUncaught`
  - **warning (Slack)**: `EmailCampaignComplaintRateHigh`,
    `EmailCampaignBounceRateHigh`, `EmailCampaignBatchLatencyHigh`,
    `EmailCampaignPendingQueueDepthHigh`
  - **info**: `EmailCampaignSchedulerErrors`
- Auto-loaded by Prometheus (`rule_files: /etc/prometheus/rules/*.yml`)
  — no prometheus.yml change.
- Severity routing already in `alertmanager.yml.tmpl`: critical →
  Telegram-critical + email; warning → default; info → 4h email digest.

**Bonus fix discovered during this work:** the `batch_latency` Timer
was originally `meterRegistry.timer(name)` which doesn't emit histogram
buckets → Prometheus `histogram_quantile()` would render empty in
Grafana. Refactored to `Timer.builder(...).publishPercentileHistogram()
.serviceLevelObjectives(1s, 10s, 30s, 60s)` registered as a `by lazy`
field. p95 / p99 panels now work.

🟦 **Needs Kirill** after this commit lands on prod:
- **Grafana auto-imports** dashboards from
  `deploy/monitoring/grafana/dashboards/` if your provisioning is set
  up (check `deploy/monitoring/grafana/provisioning/dashboards/`).
  Otherwise: `Grafana UI → Dashboards → Import → upload the JSON`.
- **Prometheus picks up the new rules file** on the next SIGHUP /
  reload. To verify: `docker compose exec prometheus promtool check
  rules /etc/prometheus/rules/email-campaigns.yml` should print "SUCCESS:
  1 rule files found".
- **Alertmanager Telegram bot** is already wired per the existing
  `alertmanager.yml.tmpl`. No new channel needed — `severity=critical`
  campaign alerts route through the same path as other criticals
  (T-Bank webhook IP mismatch, refund stale, etc.).
- **Validate end-to-end** by manually firing a test alert: in staging
  with campaigns ON, set `EMAIL_CAMPAIGNS_PAUSE_MIN_SENDS=1` + sched
  a campaign with a known-bouncing address, watch Telegram-critical
  fire `EmailCampaignAutoPauseFired`.

---

## Phase D — Staging dry-run ❌ todo (BLOCKED on Phase A + C)

🟦 **Needs Kirill** when Phase A.1 + Phase C are done:
1. `tofu apply` staging (gets UNSUBSCRIBE_HMAC_SECRET into Lockbox).
2. Run `deploy/scripts/check-email-campaigns-readiness.sh staging` —
   must exit 0 before flipping the flag.
3. `EMAIL_CAMPAIGNS_ENABLED=true` on staging.
4. Walk through the 9-step Phase D procedure in the checklist runbook.

---

## Phase E — Prod canary ❌ todo (BLOCKED on Phase D pass)

🟦 **Needs Kirill** when Phase D shows 24h clean:
1. Same `tofu apply` for prod + Lockbox secret push.
2. `EMAIL_CAMPAIGNS_ENABLED=true` on prod.
3. Create canary campaign with `userIds = [5 internal addresses]`
   (the `AudienceSpec.userIds` filter added 2026-05-17 makes this
   no-hack — just supply the IDs in the audience_filter JSON).
4. Observe 24h.

---

## Phase D-pre — Legal DPIA ✅ drafted 2026-05-17 (this commit)

**Code-side complete.** Draft DPIA lives at
[`docs/legal/dpia-email-campaigns.md`](../legal/dpia-email-campaigns.md)
— v1.0 frontmatter-stamped, mirrors the convention of S5/S7/S9 internal
legal docs (Russian, 152-ФЗ + 38-ФЗ + Приказ РКН № 178 references).

Sections covered:
1. Сведения об операторе и составе оценочной комиссии (placeholders for
   {{operator_legal_name}}, {{operator_director}}, {{operator_responsible_officer}}
   etc. — same placeholder convention as the other internal docs).
2. Описание процесса обработки (architecture, data flow diagram, recipients).
3. Цели и принцип минимизации.
4. Правовое основание (152-ФЗ ст.6 ч.1 п.1, ст.9, ст.15 + 38-ФЗ ст.18 strict opt-in).
5. Оценка рисков для прав и свобод субъектов (R-01 → R-10 with compensation measures).
6. Применённые технические и организационные меры (Приказ ФСТЭК № 21 mapping).
7. Процедура утверждения маркетингового контента (two-operator rule — 10-point checklist).
8. Срок хранения ПДн.
9. Информирование субъектов и реализация их прав (RFC 8058 unsubscribe, 3 channels).
10. Соответствие требованиям трансграничной передачи (нет — Postbox в РФ).
11. Заключение комиссии.
12. Подписи.
+ Приложение А (журнал изменений).

🟦 **Needs Kirill / Legal:**
1. Заполнить placeholders в § 1 (operator legal name, INN, OGRN, address;
   composition of comission).
2. Provide a separate ДПД (приказ о создании комиссии) если ещё нет.
3. Sign + scan + store as PDF alongside the other Sxx-numbered files.
4. Renew annually (effective_date + 1 year).

## Phase F — First real campaign ❌ todo (BLOCKED on Phase E 7-day clean)

🟦 **Needs Kirill** AND **marketing** AND **legal**:
1. Phase D + E + 7 consecutive clean days.
2. Marketing content review per the (yet-to-be-written) content review
   process (this file's Phase 5 / task #5 in our task list).
3. Legal DPIA sign-off (task #4 — draft landed, awaiting placeholder fill + signatures).
4. Schedule ≤500-recipient campaign. Audit + monitor.

---

## Phase G — Scale-up ❌ todo

🟦 **Needs Kirill** progressively after each 7-day clean window:
500 → 2000 → 5000 → 10000. Above 10k requires a separate plan.

---

## Reference items needing Kirill (rolled up from all phases above)

This is the consolidated "I need to do" list, in execution order:

1. 🟦 **Tofu apply staging** — auto-generates `UNSUBSCRIBE_HMAC_SECRET`
   into Lockbox. Cost: ≤ 5 min.
2. 🟦 **Push `UNSUBSCRIBE_HMAC_SECRET` to prod Lockbox** —
   `gen-secrets.sh --only ...` + `yc lockbox payload add-entry`. Cost:
   ≤ 10 min on a machine with yc CLI auth'd for prod.
3. ✅ **Phase C dashboard + alerts landed** in the same commit chain.
4. 🟦 **Verify Grafana auto-import** picked up `email-campaigns.json`
   on the next prod deploy (or manual import). Reload Prometheus to
   load `email-campaigns.yml`. Optionally fire an end-to-end test alert
   from staging. Cost: ≤ 15 min.
5. 🟦 **Phase D staging dry-run** — 9-step procedure. Cost: ≤ 1h.
6. 🟦 **Yandex Postbox quota check in YC console** — full step-by-step
   procedure now in `docs/runbooks/email-campaigns-postbox-quota.md`.
   Record snapshot in `#ops-watch`, apply 0.5×Postbox-rate rule,
   re-probe with 100-row internal test. Cost: ≤ 15 min for the check,
   plus 1-3 business days IF you need a quota-increase ticket.
7. 🟦 **Legal DPIA sign-off** — `docs/legal/dpia-email-campaigns.md`
   drafted; fill in placeholders + comission signatures. Cost:
   depends on legal turnaround.
8. 🟦 **Marketing content review process formalisation** —
   `docs/runbooks/email-campaigns-content-review.md` drafted.
   Sign off on the 2-person rule with marketing lead + IS officer +
   responsible-for-PD officer. Decide whether to ship the hardening
   roadmap (V56 migration + /approve + /reject endpoints) before or
   after first real campaign. Cost: depends on internal alignment.
9. 🟦 **Phase E prod canary** — 5 internal addresses + 24h observation.
   Cost: ≤ 2h active + 24h passive.
10. 🟦 **Phase F first real campaign ≤500** — joint with marketing.
11. 🟦 **Phase G scale-up** progressively over weeks.

---

## What Claude is doing in parallel (no Kirill needed)

- ✅ Task #3: Grafana dashboard JSON + Alertmanager rules (`b5ce214`).
- ✅ Task #4: 152-ФЗ DPIA draft (`8f1e51f`).
- ✅ Task #5: Marketing content review process draft (`91a3437`).
- ✅ Task #6: Yandex Postbox quota check procedure (`9769638`).
- ✅ Task #7: Re-audit fixes (083ca93 + e978d30).

### Plan-vs-code gap closure (2026-05-17 evening)

- ✅ **5-min sliding-window auto-pause** — plan said this was supposed
  to exist; the original implementation only did lifetime ratio. Added
  `pauseThresholdWindowMinutes` config (default 5, 0 = disabled),
  `EmailCampaignSendRepository.countWindowEvents`, and dual-check
  (lifetime OR window) in `EmailCampaignAutoPauseService`. 4 new unit
  tests + audit-log records the `trigger` field so investigators know
  which check fired.
- ✅ **k6 send-rate scenario** — plan's "Send rate matches configured
  rate ±10 % under k6 load" had no automation. Added
  `load-tests/k6/scenarios/campaign-send-rate.js` that schedules a
  campaign, polls `/actuator/prometheus`, and asserts the observed
  rate plateaus within ±10 % of `EXPECTED_RATE` for ≥80 % of
  post-warmup samples.
- ✅ **Pre-flight readiness script** — `deploy/scripts/check-email-campaigns-readiness.sh`
  runs 9 blocking checks (backend health, Lockbox secrets, Postbox
  identity, admin endpoint, Grafana dashboard, Prometheus rule group)
  before flipping the flag. Phase D step 0 references it.
- ✅ **V56 two-operator technical enforcement** — `email_campaigns.approved_by_user_id`
  column + `/approve` + `/reject` endpoints + new error codes
  + audit events `EMAIL_CAMPAIGN_REVIEW_APPROVED` / `_REJECTED` +
  6 new unit tests. `/schedule` rejects 409 `EMAIL_CAMPAIGN_NOT_APPROVED`;
  `/approve` rejects 409 `EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN`.
- ✅ **Admin UI (qleex-web)** — `/admin/email-campaigns/` list +
  create-draft + detail pages with Approve / Reject / Schedule / Pause
  / Resume / Cancel / Delete buttons conditional on status + approval.
  Friendly toast for the 409 codes above. 12 new vitest tests + 3
  permission tests. Shipped in qleex-web commit `7f0561e`.

---

## Related

- `email-campaigns-flag-on-checklist.md` — the static procedure (what to do).
- `email-campaigns-pause-resume.md` — operational ops controls.
- `email-campaigns-bounce-storm.md` — recovery procedure.
- `email-campaigns-snapshot.md` — audience snapshot semantics.
- `docs/adr/0011-marketing-consent-gate-campaign-extension.md` — consent gate design.
- `docs/secrets-rotation.md` — secret rotation playbook (now includes UNSUBSCRIBE_HMAC_SECRET).
