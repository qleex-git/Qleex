# Email engine cutover — MJML → react-email (Phase 3)

> ✅ **CUTOVER LANDED 2026-06 (commit f2834303)** and ✅ **PHASE 4 MJML RETIRE LANDED 2026-06
> (commit c206b8ce).** `app.email.engine` default is `react_email`; the MJML toolchain
> (sources, compiled output, `mjml`/`juice` deps) is **deleted** — react-email is the only
> engine, `.tsx` → `templates/email/`. The pre-retire rollback net (`EMAIL_ENGINE=mjml`) no
> longer exists. The historical staged-cutover guidance below is retained for reference only.
> Remaining: **Phase 4b** (`deploy/scripts/phase4b-engine-flag-retire.sh`) removes the now-vestigial
> `EmailEngineFlag` plumbing + `app.email.engine` config — a separate cleanup, scoped but not yet run
> (touches ~15 files incl. `EmailTemplateRenderer`/`YandexPostboxEmailProvider`; needs manual fixup
> beyond the script's sed passes, then full-suite verify).

> **When to read this**: Step 4 of the Windows-side punch list
> (`docs/runbooks/email-readiness-status-2026-05-18.md`). Trigger
> condition: Steps 0-3 done, all preflight scripts exit 0, the 84-cell
> Phase 1.5 GATE matrix all green.
>
> **Lifecycle**: kept while the engine flag is live; archived by
> `deploy/scripts/phase4b-engine-flag-retire.sh` once the flag is
> removed entirely (T+30d after Phase 4 retire). After archival, the
> only engine is `react-email` and this document is no longer applicable.

ADR `docs/adr/0012-react-email-migration.md` is the design reference.
Plan: `docs/plans/react-email-migration.md` §Phase 3.

## What the cutover actually is

Two configuration knobs in `application-prod.yml`, both read by
[`EmailEngineFlag`](../../src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt):

```yaml
app:
  email:
    engine: ${EMAIL_ENGINE:mjml}       # global default
    engine-by-template:                # surgical per-template override
      otp-login: react_email
      booking-confirmed: react_email
      # …
```

`EmailEngineFlag.resolve(template)` consults `engine-by-template[template]`
first, falls back to `engine`. The cutover is a staged migration of
templates from the implicit `MJML` default to explicit `REACT_EMAIL`
overrides — and finally, once every active template carries the
override OR has been verified visually, a single commit flips the
global default to `react_email` and clears the override map.

The flag is **config-server-reloadable**: per-template overrides take
effect without a redeploy. Only the global-default flip needs a
deployment because it's baked into `application-prod.yml`. This is
deliberate — it gives surgical rollback granularity in the soak window.

## Pre-cutover gate (must ALL be green before Wave 1)

Verify each item; refuse to proceed if any one is ✗:

- [ ] DNS records published. qleex.com is delegated to Cloudflare nameservers
  (joan/johnathan.ns.cloudflare.com), not Yandex Cloud DNS — publish via
  `bash deploy/scripts/publish-dns-cloudflare.sh` (idempotent). Then verify
  with `bash deploy/scripts/check-email-dns.sh qleex.com` (exits 0 when
  DKIM ×3, SPF, DMARC, MTA-STS, TLS-RPT are all live).
- [ ] `bash deploy/scripts/check-email-campaigns-readiness.sh staging` exits 0.
- [ ] `EXPECTED_EMAIL_ENGINE=react_email bash deploy/scripts/check-email-campaigns-readiness.sh staging` check #11 passes against staging once you've flipped staging (per Wave matrix below).
- [ ] Phase 1.5 GATE — 84-cell mail-client matrix (`docs/runbooks/email-rx-phase1-gate.md`) fully ticked, no FAIL.
- [ ] Synthetic monitor enabled in Lockbox (`EMAIL_SYNTHETIC_ENABLED=true` + `EMAIL_SYNTHETIC_RECIPIENT` set) and the daily probe has been green for ≥3 consecutive days on staging.
- [ ] Grafana panel `email-migration-soak-status` defined and reachable; alert rules in `deploy/monitoring/prometheus/rules/email-synthetic.yml` loaded.
- [ ] Receipts (`payment-receipt`, `refund-receipt`, `tip-receipt`) — **stay on MJML** per the per-template-override exception until 30d post-payments-flag-flip. They are NOT part of this cutover. Per the file-level KDoc in their `.tsx` and the rationale in [`react-email-migration-progress.md`](../../../../.claude/projects/-Users-kirill-Documents-projects-Qleex/memory/react-email-migration-progress.md).
- [ ] `campaign-body` — requires §11.5 two-operator approval against the migrated HTML before its flip. If §11.5 is not yet flag-on, keep `campaign-body` MJML and add it to the overrides later.

## Staged rollout — per-template waves on staging, then prod

Each wave is a config-only change: edit `application-prod.yml`,
push to master, the deploy pipeline restarts pods which reload the
config. No code changes. Each wave bakes for 24-48 h before the next.

### Wave 1 — Auth / OTP / security (4 templates, T+0)

These have the smallest blast radius (one-time codes, sent once,
verified within minutes — easy to spot anomalies).

```yaml
app:
  email:
    engine: mjml                       # default unchanged
    engine-by-template:
      otp-login:           react_email
      magic-link-login:    react_email
      email-add-verify:    react_email
      email-change-verify: react_email
```

Monitor for 24 h. Synthetic probe must stay green; the
`EMAIL_ENGINE_FLIPPED` audit event fires on each pod restart (Phase 6.6
emitter); bounce + complaint counters in Grafana `email-campaigns`
dashboard stay below their thresholds.

### Wave 2 — Booking lifecycle (5 templates, T+1d)

Highest volume after OTP. If any client misrendering exists, this is
where it surfaces.

```yaml
app:
  email:
    engine-by-template:
      # …previous overrides retained…
      booking-created:     react_email
      booking-confirmed:   react_email
      booking-cancelled:   react_email
      booking-rescheduled: react_email
      booking-completed:   react_email
```

24-48 h soak. Pay extra attention to bounce rate from common consumer
mailbox providers (Yandex Mail, Mail.ru) — these are the canary for
DKIM / SPF / DMARC drift you might have missed in DNS preflight.

### Wave 3 — Reminders + remaining booking (4 templates, T+3d)

```yaml
      reminder-24h:        react_email
      reminder-1h:         react_email
      booking-no-show:     react_email
      booking-reassigned:  react_email
```

### Wave 4 — Lifecycle / security / engagement (remaining active templates, T+5d)

```yaml
      account-welcome:               react_email
      account-locked:                react_email
      password-changed:              react_email
      new-device-login:              react_email
      account-deletion-confirmed:    react_email
      data-export-ready:             react_email
      aftercare-instructions:        react_email
      gift-card-activated:           react_email
      waitlist-slot-available:       react_email
      abandoned-booking-recovery:    react_email
      recurring-series-created:      react_email
      recurring-series-cancelled:    react_email
      daily-summary:                 react_email
      review-created:                react_email
      email-changed-confirmed:       react_email
      email-reverted:                react_email
      email-change-alert:            react_email
```

48-h soak after Wave 4. The full 27-template surface (34 active minus
3 receipts minus 4 already-flipped Wave 1 OTP set, plus campaign-body
deferred) is now running on react-email. If you reach this point with
no rollbacks, the global flip is safe.

### Cutover commit (T+7d)

One-line PR:

```diff
--- application-prod.yml
+++ application-prod.yml
 app:
   email:
-    engine: ${EMAIL_ENGINE:mjml}
+    engine: ${EMAIL_ENGINE:react_email}
     engine-by-template:
-      otp-login: react_email
-      # …all the lines from Waves 1-4…
+      payment-receipt:  mjml          # 54-ФЗ fiscal — stay until 30d after payments-flag-flip
+      refund-receipt:   mjml
+      tip-receipt:      mjml
+      # campaign-body kept MJML until §11.5 two-operator re-approves the rx body
+      campaign-body:    mjml
```

Push to master, deploy. Now `engine: react_email` is the default and
only the receipts (+ optionally `campaign-body`) override back to MJML.

Verify with:

```bash
EXPECTED_EMAIL_ENGINE=react_email bash deploy/scripts/check-email-campaigns-readiness.sh production
```

(Check #11 must report `EMAIL_ENGINE effective=react_email`.)

## Monitoring matrix — what kills the cutover

If any of these crosses threshold during ANY wave, you rollback the
offending template (see next section). Thresholds come from
`deploy/monitoring/prometheus/rules/email-synthetic.yml` and
`email-campaigns.yml`.

| Signal | Threshold | Action |
|---|---|---|
| `email_synthetic_send_failed_total` non-zero in 1 h window | any | Rollback the offending template |
| `email_synthetic_render_error_total` non-zero | any | Rollback (rendering broke at runtime) |
| Bounce rate per template > 0.5 % over 1 h | any | Rollback + Postbox dashboard inspection |
| Complaint rate per template > 0.1 % over 1 h | any | Rollback + send-suppression check |
| `EMAIL_ENGINE_FLIPPED` audit count diverges from expected pod restart count | > 1 | Boot validator probably soft-failed silently; inspect logs |
| Grafana `email-migration-soak-status` panel turns yellow/red | yellow/red | Stop the next wave; investigate |
| Synthetic probe daily report flags any (template × locale) cell | any | Rollback that template specifically |

Send-rate drop (< 50 % of 7-day baseline) is **also a rollback trigger**
— it usually means a template that's supposed to send is throwing at
render time and the outbox handler short-circuits silently.

## Rollback procedures

### Per-template (config reload, no deploy, ~60 s effect)

When ONE template misbehaves and the rest are fine:

```yaml
app:
  email:
    engine-by-template:
      booking-confirmed: mjml         # was: react_email
```

Push as `fix(email): rollback booking-confirmed to MJML pending
investigation`. After the deploy reloads config (~60 s), check the
`EMAIL_ENGINE_FLIPPED` audit row fired and that the next synthetic
probe for that template renders from MJML.

### Global default (full rollback to MJML for everything)

If multiple templates regress simultaneously and you cannot isolate
the cause to one, flip the global default back:

```yaml
app:
  email:
    engine: mjml                       # was: react_email
    engine-by-template: {}             # clear the per-template map
```

Push as `revert(email): roll back global engine to MJML`. Same ~60 s
config reload. Audit chain captures the flip via the boot emitter on
the next pod restart.

### Code-side rollback (catastrophic)

If both engines are broken — extraordinarily unlikely since MJML was
the stable baseline — `git revert` the cutover commit and `git push
origin master`. Deploy pipeline auto-restores.

## Post-cutover soak (T+0..T+14d)

After the global-default flip, watch:

- Daily synthetic probe report (sent to `synthetic@qleex.com`) green for 14 consecutive days.
- Postbox sender reputation in Yandex Cloud dashboard stays above 95 %.
- No spike in `email_synthetic_*` Prometheus counters.
- No `EMAIL_ENGINE_FLIPPED` audit row that you didn't intend.
- `Grafana → email-migration-soak-status` panel green every day.

On day 14 with all of the above clean: the gate to **Phase 4 retire**
(`deploy/scripts/phase4-mjml-retire.sh`) is open. Phase 4 deletes the
MJML toolchain entirely — see `docs/runbooks/phase4-mjml-retire.md`.

## Receipts exception — keep MJML until 30d post-payments-flag-flip

When the payments flag eventually flips on, fiscal receipts
(`payment-receipt`, `refund-receipt`, `tip-receipt`) go live. ADR 0012
defers their migration to 30 d after that flip because a regression in
the fiscal layout is high-blast-radius (54-ФЗ compliance, OFD
acknowledgement). The override stays. Migrate them later with a
dedicated mini-cutover that mirrors Waves 1-4 above but scoped to
those three templates only.

## Sign-off checklist for Phase 4 retire

Before running `deploy/scripts/phase4-mjml-retire.sh`:

- [ ] Global default is `react_email` (check #11 confirms).
- [ ] 14-day soak metrics all green.
- [ ] Only receipt overrides remain (+ optionally `campaign-body`).
- [ ] No rollback events in the past 7 days.
- [ ] Stakeholder explicit go (logged in this file's git history as a `chore(email): Phase 4 sign-off` commit).

When all five tick, proceed to Step 5 of the Windows-side punch list.
