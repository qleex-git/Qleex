# Runbook — Email synthetic-template monitor (ADR 0012 §Phase 6.3)

## What it is

A daily scheduled job that renders + sends EVERY active email template
(`EmailPreviewFixtures.ALL_TEMPLATES`, today 34 templates) in both RU
and EN locales to a single engineering-controlled mailbox. Each probe
exercises the full pipeline: i18n bundle lookup, Thymeleaf
substitution, react-email (or MJML per the active engine flag) render,
size-cap + 8-header compliance assertion, Postbox API submission,
DKIM signing, recipient-MX delivery.

**Companion to** [Email canary](../runbooks/email-canary.md) (every 15 min,
ONE template — catches pipeline breakage fast). The synthetic monitor
catches per-template render regressions and per-template-class delivery
quirks (size cap, link-rewriting, fiscal headers, plural rendering)
that the single-template canary cannot see.

## Configuration

```yaml
app:
  email:
    synthetic:
      enabled: true                          # default false in all profiles
      recipient: synthetic@qleex.com          # required when enabled
      cron: '0 0 4 * * *'                     # 04:00 UTC daily
      pace-ms: 750                            # space probes ~1.3/s to spread quota burn
```

In production: set `EMAIL_SYNTHETIC_ENABLED=true` and
`EMAIL_SYNTHETIC_RECIPIENT=synthetic@qleex.com` in the Lockbox
`qleex-prod-app-env` secret. Restart pods.

`EmailSyntheticStartupValidator` (Spring `@Component`, runs at
`@PostConstruct`) BLOCKS startup with `IllegalStateException` when:
1. `enabled=true` AND `recipient` is blank.
2. `recipient` equals `app.email.canary.recipient` (would break
   webhook bucket separation).
3. `recipient` is on a public-mail domain (`gmail.com`, `mail.ru`,
   `yandex.ru`, etc. — a real user collision would pollute metrics).

## Metrics

| Counter | Tags | Source |
|---|---|---|
| `email.synthetic.sent` | `template`, `locale` | `EmailSyntheticTemplateMonitor` (send time) |
| `email.synthetic.render.fail` | `template`, `locale`, `reason` | render-time exception class |
| `email.synthetic.send.fail` | `template`, `locale`, `reason` | Postbox SDK throw |
| `email.synthetic.run.completed` | — | once per scheduler fire, end of run |
| `email.synthetic.delivered` | `template` | `PostboxWebhookEventDispatcher` on `Delivery` event for synthetic recipient |
| `email.synthetic.bounce` | `template` | `PostboxWebhookEventDispatcher` on `Bounce` event for synthetic recipient |
| `email.synthetic.complaint` | `template` | `PostboxWebhookEventDispatcher` on `Complaint` event for synthetic recipient |

Cardinality: 34 templates × 2 locales × ~5 exception classes ≈ 340
series per send-side counter; 34 × 3 event kinds = 102 webhook-side
series. Total < 500. Within Prometheus comfort zone.

Bucketing identity: recipient-match. The webhook dispatcher looks up
the `NotificationDelivery` row by `providerMessageId`, then routes to
synthetic counters when `row.recipient` equals
`app.email.synthetic.recipient`. The `eventType` field (set to
`SYNTHETIC_PROBE_<TEMPLATE>` by the scheduler) carries the template
name through to webhook time even when the row's metadata is otherwise
indistinguishable from a real send.

## Alert rules (Grafana / Alertmanager)

See `deploy/monitoring/prometheus/rules/email-synthetic.yml`. Five
alerts:

| Alert | Severity | Fires when |
|---|---|---|
| `EmailSyntheticRenderFailure` | critical | ≥ 1 render failure in 1h |
| `EmailSyntheticBounce` | critical | ≥ 1 bounce in 24h |
| `EmailSyntheticSendFailure` | warning | ≥ 1 send failure in 1h |
| `EmailSyntheticComplaint` | warning | ≥ 1 complaint in 7d |
| `EmailSyntheticDidNotRun` | warning | `run.completed` is zero over 25h |

## Operator playbook

### §Render failure

`email.synthetic.render.fail` incremented. The template, the i18n
bundle, the Thymeleaf bridge, or react-email produced an exception
during render. SAME code path runs for every real user send → real
users will hit the same exception on the next OTP / booking / reminder.

**Triage**:
1. Identify failing pair:
   ```
   sum by (template, locale, reason) (increase(email_synthetic_render_fail_total[2h]))
   ```
2. Reproduce locally:
   ```
   ./gradlew bootRun --args='--spring.profiles.active=local'
   curl -s http://localhost:8080/api/v1/admin/email-preview/<template>?locale=<ru|en>
   ```
3. Common causes:
   - Missing i18n key (`NoSuchMessageException`) — add to BOTH
     `messages/email/email.properties` AND `email_ru.properties`.
   - Render-fixture drift (`EmailPreviewFixtures.seedModel` missing a
     model variable the template now references) — extend fixtures.
   - react-email component bug — check ADR 0012 §Phase 1.5 GATE
     status; flip the per-template engine override back to MJML as
     surgical rollback.

### §Send failure

`email.synthetic.send.fail` incremented. Render succeeded; Postbox API
or network failed.

**Triage**:
1. Cross-reference with `EmailCanarySendFailure` (canary fires every
   15 min). Coincident firing = systemic Postbox issue (auth, quota,
   downstream MX). Solo synthetic firing = per-template issue (size
   cap, attachment, fiscal headers).
2. Check Postbox dashboard at <https://console.yandex.cloud/folders/<folder-id>/postbox>
   for rejection reason.

### §Bounce

`email.synthetic.bounce` incremented. The engineering-controlled
recipient bounced. Almost always one of:
1. Mailbox over quota → check inbox storage, archive.
2. Mailbox MX misconfig → `dig MX qleex.com` against the recipient
   domain, verify expected response.
3. Sender-side DKIM regression → check `email.canary.lag` — if also
   broken, the issue is sender-side not recipient-side.

**Action**: until fixed, set `EMAIL_SYNTHETIC_ENABLED=false` to silence
the alert. Re-enable after recipient mailbox repaired.

### §Complaint

`email.synthetic.complaint` incremented. The engineering inbox marked
a probe as spam. Configuration drift.

**Triage**:
1. Confirm the recipient mailbox is still engineering-controlled.
2. Verify no one added the address to a personal spam filter
   (e.g. forwarded to a personal Gmail that auto-filters).
3. Remove the recipient from Postbox suppression list (the complaint
   triggers automatic suppression by
   `EmailSuppressionService.recordComplaint`; without removal the
   monitor permanently no-ops at the suppression check).

### §Did not run

`email.synthetic.run.completed` is zero for > 25h.

**Triage**:
1. Check boot logs for `EmailSyntheticStartupValidator` IllegalStateException.
2. Check `job.skipped{job="email-synthetic-template-probe"}` —
   non-zero = another pod held the scheduler lock past the daily fire.
3. Check `job.failed{job="email-synthetic-template-probe"}` — non-zero
   = the executor's outer-level exception handler caught an
   unrecoverable error (OOM, interrupted). Check JVM heap and pod
   memory.
4. If all of the above are clean, the @Scheduled annotation may not
   have fired. Verify `app.email.synthetic.cron` matches the expected
   timezone (UTC, not local).

## Quota math

- 34 templates × 2 locales = 68 sends/day = ~2 040 sends/month.
- At 750ms pace, wall-time ~ 60s for a single run.
- Postbox free tier: 1k mail/day → 68 fits with 932 headroom for
  real user transactional sends. **Verify** monthly that real-user
  send volume + synthetic doesn't exceed the configured Postbox
  daily quota for the env.

## Why not consolidate with the canary?

The canary's purpose is high-frequency (15min) signal on
pipeline-level health: Postbox auth + DNS + DKIM + render-without-
exception. Adding 68 templates per fire = 4× user-traffic ceiling on
quota burn (4 fires/hour × 68 × 24h ≈ 6.5k sends/day, blows free tier).

The synthetic monitor's purpose is broad per-template coverage at low
frequency. Combining them would either dilute the canary's response
time (24h fire interval can't catch a 15-min outage) or blow the
quota envelope.

Two separate signals, two separate recipients, separate metric
prefixes. Convention extended to whatever monitors come later
(per-locale-only monitor, per-engine-only monitor, etc.).

## Disabling temporarily

```
EMAIL_SYNTHETIC_ENABLED=false
# restart pods
```

The `@ConditionalOnProperty` annotation on
`EmailSyntheticTemplateMonitor` means the bean is not registered when
disabled — no scheduler fires, no metrics emit. The
`EmailSyntheticStartupValidator` short-circuits silently. Re-enable by
flipping back to `true` and restarting.

## Pre-master-merge requirements

Before merging mac-dev → master:
1. `EMAIL_SYNTHETIC_TOKEN` / `EMAIL_SYNTHETIC_RECIPIENT` is in Lockbox
   `qleex-prod-app-env`. (The recipient mailbox itself must exist and
   accept mail — provision before flipping `enabled=true`.)
2. The Grafana alert rules at `deploy/monitoring/prometheus/rules/email-synthetic.yml`
   are loaded (Prometheus `rule_files:` glob picks them up
   automatically; reload Prometheus or wait for the next config
   reload cycle).
3. Optional: dry-run on staging with `enabled=true` for 24h to verify
   the alert firing thresholds aren't too noisy for the real
   per-template render-error baseline.
