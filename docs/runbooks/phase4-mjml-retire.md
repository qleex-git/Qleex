# Runbook — Phase 4 MJML retire (`phase4-mjml-retire.sh`)

The Phase 4 retire automation removes the MJML engine from
`qleex-git/Qleex` once the 14-day post-cutover soak is green. It is the
final code-change of the react-email migration (ADR 0012); a 30-day
follow-up (Phase 4b) removes the kept-for-paranoia `EmailEngineFlag`
plumbing.

This runbook is the operator-facing companion to
`deploy/scripts/phase4-mjml-retire.sh`. It describes when to run the
script, what it does, how to verify success, and how to recover from
partial-apply failure.

## Preconditions

ALL must be true before the script's precheck phase passes:

| # | Condition | How to verify |
|---|---|---|
| 1 | Phase 3 cutover landed | `grep '^  engine: react_email' src/main/resources/application-prod.yml` |
| 2 | Cutover deployed to prod | Check `git log master --oneline | head -5` for the cutover commit + verify the deploy ran |
| 3 | 14 consecutive green soak days | Grafana panel `email-migration-soak-status` |
| 4 | Zero render-regression GH issues | `gh issue list --label email-render-regression --state open` |
| 5 | No per-template MJML override active | `grep -E '^\s+[a-z0-9-]+:\s*mjml$' src/main/resources/application-prod.yml` (must return nothing) |
| 6 | Working tree clean | `git status --porcelain` (must return nothing) |
| 7 | On master branch | `git rev-parse --abbrev-ref HEAD` |

## Dry-run procedure

```bash
cd ~/Documents/projects/Qleex
git checkout master
git pull origin master

bash deploy/scripts/phase4-mjml-retire.sh --dry-run
```

Expected output: every step prefixed `[DRY]`, no working-tree changes,
operator-checklist printed at the end. Use this to verify the script's
logic against the live config BEFORE committing to the retire.

If precheck fails:
- **engine: not react_email** — Phase 3 cutover hasn't landed.
  STOP. Complete cutover first.
- **per-template MJML override active** — operator left a surgical
  rollback in place. Resolve (remove override OR escalate the
  template's regression) before retire.
- **working tree not clean** — commit/stash first.
- **email-src-rx/ has < 30 .tsx files** — Phase 3 was incomplete.
  Should never happen post-cutover; investigate.

## Real run procedure

```bash
cd ~/Documents/projects/Qleex
git checkout master
git pull origin master

bash deploy/scripts/phase4-mjml-retire.sh
```

The script will:
1. Re-run precheck (same checks as `--dry-run`).
2. Interactively prompt: "Confirm all above are TRUE [yes/N]". Type
   `yes` only after you've verified the 14-day soak + zero regressions.
3. Execute file ops via `git rm` + `git mv` (changes staged
   automatically).
4. Apply sed-patches to the files that reference `email-rx/`/`email-src-rx/`
   paths — 3 Kotlin main-sources (EmailTemplateRenderer, EmailTemplateConfig,
   EmailEngineFlag), 4 test files (ReactEmailPhase1GateTest, ReactEmailPilotSmokeTest,
   OutlookButtonHasVmlFallbackTest, EmailHeadDarkModeTest), 3 JS/sh scripts
   (build-email-templates.js, check-email-size-cap.sh, check-email-no-utext.sh),
   the preview-render-thymeleaf.mjs dev tool, and one comment in application.yml.
   (List expanded 2026-05-22 — original script missed the test files and the
   helper scripts; without those patches the post-retire build failed.)
5. Drop `mjml` + `juice` from package.json + `npm install`.
6. `git rm` the now-obsolete MjmlVsReactEmailSemanticDiffTest.kt.
7. Run `./gradlew compileEmailTemplates && ./gradlew test ktlintMainSourceSetCheck`
   to verify the post-retire state builds + passes the full backend
   suite. If verification fails, the script exits 1 — see "Recovery"
   below.
8. Print an operator checklist for the manual-review items that don't
   automate cleanly (CLAUDE.md prose, Dependabot dismissal, plan-doc
   status).

After the script succeeds:
1. Review the staged changes:
   ```bash
   git status
   git diff --cached
   ```
2. Walk through the operator checklist the script printed. Apply each
   item by hand (CLAUDE.md prose update, runbook edits, etc.).
3. Stage the manual edits:
   ```bash
   git add CLAUDE.md docs/plans/react-email-migration.md
   git add ~/.claude/rules/common/email-templating.md   # if applicable
   ```
4. Commit with the template the script printed.
5. Push to master:
   ```bash
   git push origin master
   ```
6. Dismiss the Dependabot alerts manually:
   - <https://github.com/qleex-git/Qleex/security/dependabot>
   - For `mjml@4.15.3`: dismiss with reason "Fixed via react-email migration (ADR 0012)".
   - For `html-minifier@4.0.0`: same reason.
7. Schedule the 30-day Phase 4b reminder. Phase 4b retires the
   `EmailEngineFlag` + `EmailEngineProperties` + `EmailEngineAuditEmitter`
   + `EmailEngineStartupValidator` plumbing. Mark on your calendar.

## Recovery

If the script exits 1 at any step after FILE OPS (B), the working tree
is in a partially-retired state. Recover with:

```bash
git reset --hard HEAD
git clean -fd
```

This reverts every staged change. Re-run the script after fixing the
underlying issue (most common: a test failure that the script's
verification step caught).

Common verification failures + fixes:
- `compileEmailTemplates` fails with "template not found" — the
  EmailTemplateConfig.kt or EmailTemplateRenderer.kt sed-patch missed
  a path reference. Grep for `email-rx` in the Kotlin tree, fix by
  hand, re-run from scratch.
- `ktlint` fails on the touched Kotlin files — sed inserted unexpected
  whitespace. Run `./gradlew ktlintFormat` to auto-fix.
- A snapshot test fails — the rename moved a fixture path. Update the
  snapshot path expectation or regenerate snapshots
  (`./gradlew test -Dsnapshot.update=true`).

## What the script intentionally does NOT do

- **Push.** All changes stay local until operator runs
  `git push origin master`. This is deliberate — Phase 4 retire is
  the final closeout of a multi-month migration; operator review
  catches anything the script missed before it goes prod.
- **Touch EmailEngineFlag / EmailEngineProperties / etc.** Plan §Phase 4
  recommends keeping these for 30 days as paranoia (one config-reload
  rollback if a latent MJML-shape bug surfaces despite the soak).
  Phase 4b script (not yet written) removes them.
- **Update CLAUDE.md / runbooks / plan docs.** Prose edits don't
  automate cleanly (context-sensitive language changes). The
  operator checklist enumerates them.
- **Dismiss Dependabot alerts.** Requires GitHub UI interaction.
- **Run `npm audit fix --force`.** That can cascade-update unrelated
  deps. The script just drops the MJML-side packages and runs a clean
  `npm install` to reproduce the lockfile.

## Idempotency

The script is NOT idempotent — running it twice on the same checkout
will fail at the precheck `email-src-rx/ does NOT exist` step on the
second run (the rename already happened). That's by design — the
script is intended to run exactly once in the project's lifetime, on
the day after the 14-day soak completes.

To "re-run" after partial failure: `git reset --hard HEAD` first, then
re-run from a clean state.

## Why an automated script instead of step-by-step manual procedure

- **Atomicity guarantee**: the verification step at the end gates the
  retire on a green test suite. A manual procedure could leave a
  broken state mid-edit.
- **Documented spec**: the script's source is the canonical sequence.
  Future operators (or post-mortems) can read the source to see what
  was changed and in what order.
- **Dry-run safety**: lets the operator preview the entire procedure
  against the live config before touching anything.
- **Pre-flight on Phase 3 state**: the precheck would catch a
  mis-timed retire (cutover not yet deployed, override still active,
  etc.) that a manual operator might overlook in haste.

## After Phase 4 (forward state)

After the script completes + operator pushes:
- The codebase no longer has the MJML toolchain. `email-src/` contains
  TSX sources; `templates/email/` contains react-email-rendered HTML.
- The `EmailEngineFlag` plumbing still exists but only has one
  meaningful value (`REACT_EMAIL`). The `MJML` enum value is unused
  but kept until Phase 4b (30 days later) for paranoia rollback.
- Dependabot stops surfacing the two CVEs (`mjml` mj-include path
  traversal + `html-minifier` ReDoS) because those packages are gone.
- `EmailHtmlSnapshotTest` continues to be the regression baseline
  (snapshots now exclusively cover react-email output, having been
  regenerated during Phase 3 waves).
- Phase 6.3 synthetic-template monitor continues to fire daily
  against `templates/email/<name>.html`.
- Phase 6.6 audit emitter continues to record engine-state per pod
  boot (recording `engine=REACT_EMAIL` always, until Phase 4b).
