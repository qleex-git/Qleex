# Claude Code Windows-side handoff brief

> **Lifecycle**: temporary handoff document. Delete (`git rm`) together with
> `docs/runbooks/email-readiness-status-2026-05-18.md` at Step 7 of the
> Windows-side punch list (after ADR 0012 closes).

This brief tells a fresh Claude Code session on the Windows operator
machine which files to read to execute the operator-side work created by
the Mac-side `mac-dev → master` FF-merge on 2026-05-19.

**Authority for this document**: created from a Mac code-only session on
2026-05-20 after the merge. Mac is intentionally code-only per `CLAUDE.md`
TEMP section; all cloud operations (`tofu apply`, `yc lockbox`, SSH to
prod VM `111.88.244.183`) happen from Windows where `yc` CLI is
pre-authenticated and the tofu state backend is wired.

## How to use this brief

1. Run `git pull origin master` on both `Qleex` and `qleex-web` repos
   (Windows checkout should already be on `master`; if on `mac-dev`,
   `git checkout master && git pull`).
2. Open Claude Code in the Qleex repo root.
3. Paste the opener prompt from the bottom of this file.
4. As you progress through each step of the punch list, point Claude
   at the per-step file set listed below.

## Required: bootstrap context (always)

These 4 files give the agent the overall picture. Mention them in the
first turn.

```
docs/runbooks/email-readiness-status-2026-05-18.md      # 7-step punch list — the main doc
CLAUDE.md                                                # TEMP section about Windows ops + overall arch
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/MEMORY.md   # memory index
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/infra-state-2026-05-06.md   # YC IDs, VM IP, yc/tofu paths
```

Plus one for repo-push policy:

```
~/.claude/rules/common/direct-push-authorized.md         # both repos pre-authorised for direct push to master
```

## Step 0 — UNBLOCK GitHub Actions billing (CRITICAL)

No repo files. Needed:

- URL: `https://github.com/organizations/qleex-git/billing` (org billing,
  not personal account).
- Spending-limit checks for both `qleex-git/Qleex` and `qleex-git/qleex-web`.
- The `gh run rerun --failed --workflow="..."` commands already in the
  Step 0 section of the punch list.

Until billing is restored, **nothing else can complete** — no Dependabot
PR auto-merge, no release-please, no deploy. All four post-merge
workflow runs failed with the identical billing-account error.

## Step 1 — Dependabot PR drain

```
docs/runbooks/email-readiness-status-2026-05-18.md       # Step 1 section
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/release-please-workflow.md   # squash-merge etiquette to keep release-please working
```

Targets: PR `#15` (esbuild + tsx) and `#16` (prismjs + @react-email/components)
on `qleex-git/Qleex`. Twelve older Dependabot PRs from Mar-Apr are also
stuck behind the billing gate — sweep after the two new ones land.

## Step 2 — Postbox DNS provisioning (the original §"Required operator work")

Main files:

```
deploy/scripts/check-email-dns.sh                        # preflight DNS resolver script
deploy/scripts/check-email-campaigns-readiness.sh        # campaigns preflight
docs/runbooks/email-deliverability.md                    # Postbox sender identity + Easy DKIM rotation
docs/runbooks/email-components-upgrade.md                # how to coordinate the shared package bumps
docs/dns-records-template.txt                            # required CNAME/SPF/DMARC/MTA-STS records
infra/terraform/modules/postbox/main.tf                  # Postbox TF module (identity + config sets + Cloud Function)
infra/terraform/modules/postbox/variables.tf
infra/terraform/modules/postbox/outputs.tf
infra/terraform/environments/prod/postbox.tf             # how the module wires into prod
infra/terraform/environments/staging/secrets.tf          # how Lockbox secrets are wired
infra/terraform/modules/lockbox/main.tf                  # Lockbox module
deploy/scripts/provision-postbox.sh                      # provisioning helper
deploy/scripts/gen-secrets.sh                            # HMAC secret generation (unsubscribe + webhook)
deploy/scripts/fetch-secrets.sh                          # how Lockbox is read on the VM
```

Memory for context:

```
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/secrets-storage-and-rotation.md       # 3-bucket model (Lockbox / tfvars / GH Secret), staging vs prod patterns
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/secrets-gathering-2026-05-08.md       # Phase 2 secrets status
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/feedback_yandex_s3_quirks.md          # Yandex Object Storage quirks (storage.editor < storage.admin, aws:userid)
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/feedback_warn_before_token_output.md  # secret-handling discipline in terminal output
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/infra-ci-gotchas.md                   # CI / supply-chain gotchas
~/.claude/rules/common/email-templating.md                                                        # email contract (especially Invariants 1-3)
```

## Step 3 — react-email Phase 1.5 GATE (84-cell matrix)

```
docs/runbooks/email-rx-phase1-gate.md                    # 84-cell matrix + PASS/FAIL criteria
deploy/scripts/preview-rx-pilots.sh                      # local preview server
src/main/resources/email-src-rx/otp-login.tsx            # pilot 1
src/main/resources/email-src-rx/booking-confirmed.tsx    # pilot 2
src/main/resources/email-src-rx/reminder-24h.tsx         # pilot 3
docs/adr/0012-react-email-migration.md                   # decision + off-ramp
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/react-email-migration-progress.md     # full migration context
```

## Step 4 — Phase 3 cutover commit

```
src/main/resources/application-prod.yml                  # one-line flip: app.email.engine: react_email
src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt   # code that reads the flag
docs/runbooks/email-engine-cutover.md                    # cutover runbook
deploy/scripts/rollback.sh                               # deploy rollback if something breaks
```

## Step 5 — Phase 4 MJML retire (T+14d soak after Step 4)

```
deploy/scripts/phase4-mjml-retire.sh                     # 320 lines, 7 phases, --dry-run supported
docs/runbooks/phase4-mjml-retire.md                      # step-by-step operator playbook
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/react-email-migration-progress.md     # Phase 4 section
```

## Step 6 — Phase 4b engine-flag plumbing retire (T+30d after Step 5)

```
deploy/scripts/phase4b-engine-flag-retire.sh             # 340 lines, deletes EmailEngineFlag + AuditEmitter + MigrationStatusController + Grafana dashboard
docs/runbooks/phase4b-engine-flag-retire.md              # operator checklist for manual Kotlin edits
src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt           # one of the files deleted
src/main/kotlin/com/qleex/notifications/synthetic/EmailEngineAuditEmitter.kt # another
deploy/monitoring/grafana/dashboards/email-migration.json                    # deleted dashboard (for diff review)
```

## Step 7 — close ADR + delete punch list + this file

```
docs/adr/0012-react-email-migration.md                   # status: Accepted → Closed
docs/runbooks/email-readiness-status-2026-05-18.md       # git rm
docs/runbooks/claude-code-windows-handoff.md             # git rm (this file)
deploy/scripts/check-email-campaigns-readiness.sh        # remove checks #11-13 (Phase 6.3 scaffolding)
```

## Parallel track — §11.5 email-campaigns flag-on (Phase D-G)

Only relevant if you are simultaneously enabling marketing campaigns.
The code side is already complete; only operational dry-runs and
sign-offs remain.

```
docs/runbooks/email-campaigns-flag-on-checklist.md       # static procedure
docs/runbooks/email-campaigns-flag-on-progress.md        # living tracker
docs/runbooks/email-campaigns-pause-resume.md            # ops controls (manual pause / resume)
docs/runbooks/email-campaigns-bounce-storm.md            # auto-pause recovery
docs/runbooks/email-campaigns-snapshot.md                # audience-snapshot semantics
docs/runbooks/email-campaigns-content-review.md          # V56 two-operator review checklist
docs/runbooks/email-campaigns-postbox-quota.md           # Postbox TPS quota procedure
docs/legal/dpia-email-campaigns.md                       # 152-ФЗ DPIA; committee signatures pending
deploy/monitoring/grafana/dashboards/email-campaigns.json
deploy/monitoring/prometheus/rules/email-campaigns.yml
deploy/scripts/check-email-campaigns-readiness.sh
load-tests/k6/scenarios/campaign-preview.js
load-tests/k6/scenarios/campaign-send-rate.js
```

Memory:

```
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/email-campaigns-flag-on-tracker.md    # code DONE; ops outstanding
~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/email-campaigns-plan-completion.md    # plan vs code reconciliation
```

Plan:

```
~/.claude/plans/qleex-email-campaigns.md
```

## Recommended opener for the Windows session

Paste this verbatim into the first turn of the Windows Claude Code
session (after the agent has chdir'd to the Qleex repo root):

> I'm the operator-side session on Windows. Goal: execute the
> operator-side post-merge work created by the Mac-side mac-dev→master
> FF on 2026-05-19. The main document is
> `@docs/runbooks/email-readiness-status-2026-05-18.md` (the
> "Windows-side punch list" section at the end). We work step by step
> in order 0 → 7. Mac closed everything code-side; only ops remains.
> First, read: `@CLAUDE.md`,
> `@docs/runbooks/email-readiness-status-2026-05-18.md`,
> `@docs/runbooks/claude-code-windows-handoff.md`,
> `@~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/MEMORY.md`,
> `@~/.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/infra-state-2026-05-06.md`,
> `@~/.claude/rules/common/direct-push-authorized.md`. Then report
> Step 0 status (billing) and wait for confirmation before executing.

## One-screen cheat sheet

| Working on… | Minimum file set |
|---|---|
| Session bootstrap | `CLAUDE.md` + `docs/runbooks/email-readiness-status-2026-05-18.md` + this file + `MEMORY.md` + `infra-state-2026-05-06.md` + `direct-push-authorized.md` |
| Postbox DNS (Step 2) | + every `.tf` in `infra/terraform/modules/postbox/` and `environments/prod/postbox.tf` + `deploy/scripts/check-email-dns.sh` + `email-deliverability.md` + `secrets-storage-and-rotation.md` |
| Cutover (Step 4) | + `application-prod.yml` + `EmailEngineFlag.kt` + `email-engine-cutover.md` |
| Retire Phase 4 (Step 5) | + `phase4-mjml-retire.sh` + `phase4-mjml-retire.md` |
| Retire Phase 4b (Step 6) | + `phase4b-engine-flag-retire.sh` + `phase4b-engine-flag-retire.md` |
| Email campaigns flag-on | full `email-campaigns-*.md` runbook set + Grafana / Prometheus / k6 + DPIA + tracker memory |
