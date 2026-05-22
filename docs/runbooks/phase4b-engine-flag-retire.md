# Runbook — Phase 4b EmailEngineFlag retire (`phase4b-engine-flag-retire.sh`)

The Phase 4b retire automation removes the migration-era
`EmailEngineFlag` plumbing 30 days after Phase 4 MJML retire. After
Phase 4b runs, the codebase has no remaining trace of the dual-engine
migration architecture — only react-email-rendered templates and a
single hardcoded path. ADR 0012 is fully closed.

This runbook is the operator-facing companion to
`deploy/scripts/phase4b-engine-flag-retire.sh`.

## Preconditions

| # | Condition | How to verify |
|---|---|---|
| 1 | Phase 4 retire commit landed | `git log master --oneline | grep "Phase 4 — retire MJML"` |
| 2 | ≥30 calendar days elapsed since Phase 4 | manual — operator confirms |
| 3 | Zero engine-flag rollback events | `SELECT count(*) FROM audit_events WHERE action='EMAIL_ENGINE_FLIPPED' AND metadata LIKE '%MJML%' AND created_at > <phase-4-commit-time>` should return 0 |
| 4 | No production incident in last 14 days considered MJML rollback | manual — operator confirms |
| 5 | Working tree clean | `git status --porcelain` returns nothing |

## What Phase 4b retires

Files deleted entirely (4):
- `src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt`
  (enum `EmailEngine` + `EmailEngineProperties` + `EmailEngineFlag` bean
  + `EmailEngineStartupValidator` — all four classes in one file).
- `src/main/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitter.kt`
  (Phase 6.6 boot-time audit emitter — historical audit_events rows stay
  in the V25 chain).
- `src/main/kotlin/com/qleex/internal/EmailMigrationStatusController.kt`
  (`/api/v1/admin/email-migration-status` endpoint — backed the
  email-migration-soak-status Grafana panel which Phase 4 retired).
- `src/test/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitterTest.kt`

Plus Grafana / runbook archive:
- `deploy/monitoring/grafana/dashboards/email-migration.json`
- `docs/runbooks/email-engine-cutover.md`

Single-line sed-patches (4 files, applied by script):
- `LifecycleEmailService.kt` — drop `engine` tag from
  `email.render.error` Micrometer call.
- `YandexPostboxEmailProvider.kt` — drop engine local var.
- `ReactEmailPilotSmokeTest.kt` — drop `engineByTemplate` test seed.
- `ReactEmailPhase1GateTest.kt` — same.

Multi-line edits (operator checklist — script DOES NOT automate):
- `EmailTemplateRenderer.kt` — collapse `when(engineFlag.resolve(template))`
  4-line block to `val pathPrefix = "email"`.
- Constructor + import cleanup in `EmailTemplateRenderer`, `LifecycleEmailService`,
  `YandexPostboxEmailProvider` (remove `engineFlag` param + import).
- `application.yml` — drop `app.email.engine` + `engine-by-template` block.
- `application-prod.yml` — drop the `engine: react_email` cutover line
  (script attempts sed; operator verifies).

## Why the multi-line edits are NOT automated

The Phase 4 retire script automated similar multi-line edits via sed.
Why does Phase 4b draw the line differently?

**Time drift**. Phase 4 ran in T+14 days from cutover (definite line
numbers, known structure). Phase 4b runs at T+44 days (T+30 from
Phase 4). Between Phase 4 and Phase 4b, other commits land — line
numbers shift, surrounding context changes, the `when` block may even
get touched by an unrelated refactor. A sed pattern that worked at
Phase 4 time may silently miss its target at Phase 4b time.

Phase 4 retire's targets were stable because they sat directly on top
of the Phase 3 cutover commit (operator runs Phase 4 within hours of
the 14-day soak ending). Phase 4b's targets are 44 days from the last
known-good state; operator-eyes review is the safety net.

## Dry-run procedure

```bash
cd ~/Documents/projects/Qleex
git checkout master
git pull origin master

bash deploy/scripts/phase4b-engine-flag-retire.sh --dry-run
```

Expected: every step prefixed `[DRY]`, no working-tree changes,
operator checklist printed at the end. Use to verify the precheck
fires correctly and the planned ops match the current codebase shape.

If precheck fails:
- **email-src-rx/ still exists** — Phase 4 hasn't run yet. Run Phase 4 first.
- **email-src/ has .mjml files** — Phase 4 was partial. Investigate.
- **EmailEngineFlag.kt already absent** — Phase 4b already ran. Stop.

## Real run procedure

```bash
cd ~/Documents/projects/Qleex
git checkout master
git pull origin master

bash deploy/scripts/phase4b-engine-flag-retire.sh
```

The script will:
1. Run precheck (same as dry-run).
2. Interactive prompt: "Confirm all above are TRUE [yes/N]". Operator
   must verify the 30-day window + no rollback events + no incidents.
3. `git rm` the 4 source files + 2 Grafana/runbook artefacts.
4. sed-patch the 4 single-line edits (`engine` metric tags + test seeds).
5. sed-range delete the `app.email.engine` config in application.yml.
   (Original awk pattern over-deleted 3 Postbox-section comments above
   `postbox:` because they share the same `    #` indent prefix as the
   engine-block's trailing comments. 2026-05-22 dry-run debug switched
   to a sed-range bounded by the Postbox comment header instead.)
6. sed-delete `engine: react_email` from application-prod.yml.
7. Run `./gradlew compileKotlin` — **EXPECTED to FAIL** because the
   multi-line operator-checklist edits haven't been applied yet
   (compilation errors on dangling `engineFlag` references). The
   script's verify-step reports this fail as PASS at this stage
   (paradoxical but intentional — operator applies checklist, re-runs
   manually).
8. Print operator checklist.

After the script:
1. Apply each operator-checklist item carefully.
2. Re-run verification:
   ```bash
   ./gradlew compileKotlin && \
     ./gradlew compileEmailTemplates && \
     ./gradlew test ktlintMainSourceSetCheck
   ```
   All four should pass. Any failure = checklist edits incomplete.
3. Review the full diff: `git status; git diff --cached`.
4. Commit with the template the script printed.
5. Push to master.

## Recovery

```bash
git reset --hard HEAD
git clean -fd
```

Reverts the script's work + any half-applied checklist edits.

## What's preserved (post-Phase-4b state)

- `audit_events` table: historical `EMAIL_ENGINE_FLIPPED` rows stay in
  the V25 hash chain. Future audit queries by action name continue to
  resolve.
- `docs/runbooks/phase4-mjml-retire.md` + `phase4b-engine-flag-retire.md`
  (this file): historical record of how the migration concluded.
- `docs/runbooks/email-readiness-status-2026-05-18.md`: snapshot kept
  per the file's own "Living document" note. Operator decides.
- `docs/plans/react-email-migration.md`: marked DONE end-to-end.
- `docs/adr/0012-react-email-migration.md`: stays as architectural
  record. NEVER deleted — ADRs are historical artefacts.
- `@qleex/email-components` package: stable; consumers continue
  installing via SHA-pin.
- `EmailSyntheticTemplateMonitor` (Phase 6.3): stays — it's not
  migration-specific, it's permanent email infrastructure.
- `MasterEmailAuditEmitter` ?? — only the EmailEngine-specific emitter
  goes; other audit emissions are unchanged.

## ADR 0012 status after Phase 4b

CLOSED. The react-email migration arc:

```
Phase 0  (audit + scaffold)           → DONE
Phase 1  (build pipeline + 3 pilots)  → DONE
Phase 1.5 (manual cross-client GATE)  → DONE
Phase 2  (shared components)          → DONE
Phase 3  (34 templates ported)        → DONE
Phase 3.cutover (engine flip)         → DONE
Phase 4  (MJML retire, 14d soak)      → DONE
Phase 4b (engine-flag plumbing)       → DONE  ←  this script
Phase 5  (qleex-web shared package)   → DONE
Phase 6.3 (synthetic monitor)         → DONE (permanent infra)
Phase 6.6 (audit emitter)             → RETIRED here (script deletes)
Phase 6.7 (preflight scripts)         → DONE (kept)
```
