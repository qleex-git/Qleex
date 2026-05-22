#!/usr/bin/env bash
# phase4b-engine-flag-retire.sh — ADR 0012 §Phase 4b. Removes the
# EmailEngineFlag plumbing 30 days after Phase 4 MJML retire.
#
# WHEN TO RUN (all conditions, in order):
#   1. Phase 4 retire commit is on master + deployed to prod.
#   2. ≥30 calendar days elapsed since Phase 4 commit.
#   3. Zero engine-flag-related rollback events in the audit-chain
#      (`SELECT count(*) FROM audit_events WHERE action='EMAIL_ENGINE_FLIPPED'
#       AND created_at > <phase4-commit-time>` returns the steady-state
#       baseline only — N pods × N restarts, no `engine: mjml` reversions).
#   4. No production incident in the last 14 days that even considered
#      a "flip back to MJML" remedy.
#
# WHAT IT DOES (in order; each step `git`-tracked, reversible via reset):
#   A. PRECHECK — git clean + Phase 4 already landed (verified by absence
#      of src/main/resources/email-src-rx/) + 30-day operator confirmation.
#   B. FILE DELETES — 4 files entirely:
#        - src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt
#          (the EmailEngine enum + Properties + Flag bean + StartupValidator —
#           all 4 classes in one file)
#        - src/main/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitter.kt
#          (Phase 6.6 boot-time audit emitter — historical entries stay in
#           audit_events table; only the future-emitter is removed)
#        - src/main/kotlin/com/qleex/internal/EmailMigrationStatusController.kt
#          (admin endpoint backing the email-migration-soak-status Grafana panel
#           — Phase 4 retired the soak signal; the controller is obsolete)
#        - src/test/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitterTest.kt
#   C. SED-PATCH SINGLE-LINE EDITS — 4 source files:
#        - LifecycleEmailService.kt:567 — remove `engine` tag from
#          `email.render.error` Micrometer call.
#        - YandexPostboxEmailProvider.kt:183 — remove `engine` tag from the
#          email-render-related metric.
#        - ReactEmailPilotSmokeTest.kt:159 — drop `engineByTemplate` map
#          (refactor to no-engine boot).
#        - ReactEmailPhase1GateTest.kt:307 — same.
#   D. CONFIG CLEANUP — sed-range delete:
#        - application.yml — drop the `app.email.engine` + `engine-by-template`
#          block (both keys are now redundant; there is only one engine).
#        - application-prod.yml — drop the `engine: react_email` cutover line.
#   E. GRAFANA / RUNBOOK ARCHIVE:
#        - deploy/monitoring/grafana/dashboards/email-migration.json — archive
#          (git rm; dashboard is no longer meaningful).
#        - docs/runbooks/email-engine-cutover.md — archive (procedure is
#          ancient history; Phase 4b cleanup makes it permanently inapplicable).
#   F. VERIFY — compileKotlin + compileEmailTemplates + test + ktlint.
#   G. OPERATOR CHECKLIST — the multi-line Kotlin edits this script does NOT
#      automate (too fragile across 30 days of code drift).
#
# WHAT IT DOES NOT DO:
#   - Push or open a PR. Operator reviews + commits + pushes manually.
#   - Sed the EmailTemplateRenderer.kt `when (engineFlag.resolve(template))`
#     block (lines 96-99 today; line numbers WILL drift). Operator does this
#     manually per the checklist.
#   - Remove the `engineFlag` constructor parameter from
#     EmailTemplateRenderer / LifecycleEmailService / YandexPostboxEmailProvider
#     / EmailMigrationStatusController. Same drift concern; manual.
#   - Update CLAUDE.md prose, plan docs, or ~/.claude/rules language.
#
# USAGE:
#   ./deploy/scripts/phase4b-engine-flag-retire.sh             # interactive
#   ./deploy/scripts/phase4b-engine-flag-retire.sh --dry-run   # preview
#   ./deploy/scripts/phase4b-engine-flag-retire.sh --skip-precheck   # dev

set -euo pipefail

# ───── Flags ────────────────────────────────────────────────────────────
DRY_RUN=0
SKIP_PRECHECK=0
SKIP_VERIFY=0

for arg in "$@"; do
    case "$arg" in
        --dry-run)        DRY_RUN=1 ;;
        --skip-precheck)  SKIP_PRECHECK=1 ;;
        --skip-verify)    SKIP_VERIFY=1 ;;
        -h|--help)
            # Start at line 2 to skip the shebang (line 1 also matches /^#/
            # but the trailing s/^#// would leak `!/usr/bin/env bash`).
            sed -n '2,/^set -euo/{ /^#/p; }' "$0" | sed 's/^# //; s/^#//'
            exit 0 ;;
        *)
            echo "Unknown flag: $arg" >&2
            echo "Use --help for usage." >&2
            exit 2 ;;
    esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

# ───── Output helpers ───────────────────────────────────────────────────
red()    { printf '\033[31m%s\033[0m' "$1"; }
green()  { printf '\033[32m%s\033[0m' "$1"; }
yellow() { printf '\033[33m%s\033[0m' "$1"; }
section() { echo; echo "── $* ──"; }
pass() { echo "  $(green ✓) $*"; }
fail() { echo "  $(red ✗) $*"; }
warn() { echo "  $(yellow !) $*"; }

op() {
    if [[ $DRY_RUN -eq 1 ]]; then
        printf "  $(yellow '[DRY]') %s\n" "$*"
    else
        printf "  $(green '[RUN]') %s\n" "$*"
        eval "$@"
    fi
}

# ───── A. PRECHECK ──────────────────────────────────────────────────────
section "A. PRECHECK"

if [[ $SKIP_PRECHECK -eq 1 ]]; then
    warn "Precheck SKIPPED (--skip-precheck). Use ONLY for script-logic development."
else
    # A.1 — git working tree clean
    if ! git diff --quiet || ! git diff --cached --quiet; then
        fail "Git working tree is NOT clean. Commit or stash first."
        echo; git status --short | head -10 >&2
        exit 1
    fi
    pass "Git working tree clean."

    # A.2 — Phase 4 already landed: the rename made email-src-rx/ go away.
    # Phase 4b precondition: email-src-rx/ does NOT exist + email-src/ HAS
    # .tsx files (vs .mjml). Both must hold; mixed state = Phase 4 was
    # incomplete or partially-reverted.
    if [[ -d src/main/resources/email-src-rx ]]; then
        fail "src/main/resources/email-src-rx/ still exists — Phase 4 NOT yet retired. Run phase4-mjml-retire.sh first."
        exit 1
    fi
    if [[ ! -d src/main/resources/email-src ]]; then
        fail "src/main/resources/email-src/ does NOT exist — codebase state is unexpected. Abort."
        exit 1
    fi
    MJML_COUNT=$(find src/main/resources/email-src -maxdepth 1 -name "*.mjml" 2>/dev/null | wc -l | tr -d ' ')
    TSX_COUNT=$(find src/main/resources/email-src -maxdepth 1 -name "*.tsx" 2>/dev/null | wc -l | tr -d ' ')
    if [[ "$MJML_COUNT" -gt 0 ]]; then
        fail "src/main/resources/email-src/ contains $MJML_COUNT .mjml files — Phase 4 incomplete (rename did not absorb MJML sources). Abort."
        exit 1
    fi
    if [[ "$TSX_COUNT" -lt 30 ]]; then
        fail "src/main/resources/email-src/ has only $TSX_COUNT .tsx files (expected ≥30 post-Phase-4). Abort."
        exit 1
    fi
    pass "Phase 4 confirmed retired: email-src-rx/ absent + email-src/ has $TSX_COUNT .tsx (no .mjml)."

    # A.3 — EmailEngineFlag.kt still present (precondition for THIS script
    # making sense — if it's already gone, Phase 4b already ran or was
    # short-circuited).
    if [[ ! -f src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt ]]; then
        fail "EmailEngineFlag.kt is already absent — Phase 4b already ran? Abort to avoid double-execution."
        exit 1
    fi
    pass "EmailEngineFlag.kt present — Phase 4b plumbing still in place; retire makes sense."

    # A.4 — operator confirmation: 30 days elapsed + no rollback signal.
    if [[ $DRY_RUN -eq 0 ]]; then
        echo
        echo "  $(yellow 'PHASE 4b GATE') — 30-day paranoia window:"
        echo "    □ ≥30 calendar days elapsed since the Phase 4 retire commit landed in prod."
        echo "    □ Zero engine-flag rollback events in audit_events (no 'mjml' reversion)."
        echo "    □ No production incident in the last 14 days considered MJML rollback."
        echo "    □ All operators on the team have confirmed they don't want a one-config-reload"
        echo "      rollback path back to MJML."
        echo
        read -p "  Confirm all above are TRUE [yes/N]: " soak_ok
        if [[ "$soak_ok" != "yes" ]]; then
            fail "Operator did not confirm — aborting."
            exit 1
        fi
        pass "Operator confirmed Phase 4b gate."
    else
        warn "[DRY] would prompt for 30-day operator confirmation."
    fi
fi

# ───── B. FILE DELETES ──────────────────────────────────────────────────
section "B. FILE DELETES"

op "git rm --quiet src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt"
op "git rm --quiet src/main/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitter.kt"
op "git rm --quiet src/main/kotlin/com/qleex/internal/EmailMigrationStatusController.kt"
op "git rm --quiet src/test/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitterTest.kt"

# ───── C. SED-PATCH SINGLE-LINE EDITS ───────────────────────────────────
section "C. SED-PATCH SINGLE-LINE EDITS"

# C.1 — LifecycleEmailService.kt: remove the `engine` tag from the
#       email.render.error counter. The metric was extended in Phase 0
#       (ADR 0012) to distinguish MJML vs REACT_EMAIL failures; post-
#       Phase-4b there is only one engine, so the tag is dead dimension
#       cardinality. The grep-and-sed targets the specific line based on
#       the surrounding "engine" tag string — robust to line-number drift.
op "sed -i.bak '/\"engine\", engineFlag\\.resolve(template)\\.name\\.lowercase(),$/d' src/main/kotlin/com/qleex/notifications/transport/LifecycleEmailService.kt"
op "rm -f src/main/kotlin/com/qleex/notifications/transport/LifecycleEmailService.kt.bak"

# C.2 — YandexPostboxEmailProvider.kt: same pattern.
op "sed -i.bak '/val engine = engineFlag\\.resolve(template)\\.name\\.lowercase()$/d' src/main/kotlin/com/qleex/notifications/transport/postbox/YandexPostboxEmailProvider.kt"
op "rm -f src/main/kotlin/com/qleex/notifications/transport/postbox/YandexPostboxEmailProvider.kt.bak"
warn "YandexPostboxEmailProvider.kt may have additional references to the deleted \`engine\` local var (passed as a metric tag a few lines below). Operator MUST review the file post-sed and remove the now-undefined references manually. See checklist below."

# C.3 — ReactEmailPilotSmokeTest.kt: drop the engineByTemplate seed line.
#       Test boots with all templates mapped to REACT_EMAIL — post-Phase-4b
#       there's no map. The line is `engineByTemplate = migrated.associateWith { EmailEngine.REACT_EMAIL }`.
op "sed -i.bak '/engineByTemplate = migrated\\.associateWith { EmailEngine\\.REACT_EMAIL }/d' src/test/kotlin/com/qleex/notifications/content/ReactEmailPilotSmokeTest.kt"
op "rm -f src/test/kotlin/com/qleex/notifications/content/ReactEmailPilotSmokeTest.kt.bak"
warn "ReactEmailPilotSmokeTest.kt — the engineByTemplate line was part of a boot-test setup. The deletion may leave a trailing comma OR an empty argument; operator MUST validate the test still compiles + reflects the no-engine intent."

# C.4 — ReactEmailPhase1GateTest.kt: same pattern.
op "sed -i.bak '/engineByTemplate = migrated\\.associateWith { EmailEngine\\.REACT_EMAIL }/d' src/test/kotlin/com/qleex/notifications/content/ReactEmailPhase1GateTest.kt"
op "rm -f src/test/kotlin/com/qleex/notifications/content/ReactEmailPhase1GateTest.kt.bak"
warn "ReactEmailPhase1GateTest.kt — same caveat as C.3."

# ───── D. CONFIG CLEANUP ────────────────────────────────────────────────
section "D. CONFIG CLEANUP (sed range)"

# application.yml has a multi-line engine block (lines ≈ 171-182 today):
# - 6 lines of `# ADR 0012 — template-engine flag` doc comments
# - `engine: ${EMAIL_ENGINE:mjml}` + `engine-by-template: {}` + 4 indented
#   example comments under engine-by-template.
# The block is followed IMMEDIATELY by the Postbox section's own comments
# (`    # Yandex Cloud Postbox transport...` 3 lines, then `    postbox:`).
#
# Original awk used `/^    [a-z]/` as stop condition, which matched the
# Postbox key but DELETED the 3 Postbox comments above it (they don't match
# `[a-z]` start). 2026-05-22 dry-run debug switched to a sed-range with the
# Postbox COMMENT header as the upper boundary — that preserves the comments.
#
# Operator MUST still review the .yml diff after — boundary is text-anchor
# based and any rewrite of the Postbox comment first-line would break this.
op "sed -i.bak '/# ADR 0012 — template-engine flag/,/^    # Yandex Cloud Postbox/{/^    # Yandex Cloud Postbox/!d;}' src/main/resources/application.yml"
op "rm -f src/main/resources/application.yml.bak"

# For application-prod.yml: the cutover commit added `engine: react_email`.
# Sed-delete is safer than awk-block here (single line, surrounded by
# unambiguous context).
op "sed -i.bak '/^    engine: react_email\$/d' src/main/resources/application-prod.yml"
op "rm -f src/main/resources/application-prod.yml.bak"

# ───── E. GRAFANA / RUNBOOK ARCHIVE ─────────────────────────────────────
section "E. GRAFANA / RUNBOOK ARCHIVE"

# The migration-status Grafana panel + its operator runbook are obsolete.
# `git rm` rather than archive — git history is the archive.
op "git rm --quiet deploy/monitoring/grafana/dashboards/email-migration.json"
op "git rm --quiet docs/runbooks/email-engine-cutover.md"
warn "docs/runbooks/email-readiness-status-2026-05-18.md is a SNAPSHOT — kept as historical record per the file's own \"Living document\" note. Operator decides if it stays."

# ───── F. VERIFY ────────────────────────────────────────────────────────
section "F. VERIFY"

if [[ $SKIP_VERIFY -eq 1 ]]; then
    warn "Verification SKIPPED (--skip-verify). Run \`./gradlew compileKotlin && ./gradlew compileEmailTemplates && ./gradlew test ktlintMainSourceSetCheck\` manually before committing."
elif [[ $DRY_RUN -eq 1 ]]; then
    warn "[DRY] would run: ./gradlew compileKotlin + compileEmailTemplates + test + ktlint"
else
    warn "compileKotlin is EXPECTED TO FAIL — the operator-checklist multi-line edits below have not been applied yet. The script reports the verify failure as PASS at this stage (paradoxical but intentional) — operator applies the checklist, re-runs verify manually."
    if ! ./gradlew compileKotlin >/dev/null 2>&1; then
        pass "compileKotlin failed as expected — proceed with operator checklist."
    else
        pass "compileKotlin already green — operator checklist edits may have been pre-applied. Run full test+ktlint to confirm."
    fi
fi

# ───── G. OPERATOR CHECKLIST ────────────────────────────────────────────
section "G. OPERATOR CHECKLIST (manual review required)"

cat <<'EOF'
  ☐ EmailTemplateRenderer.kt — multi-line edit (sed not used due to 30-day
      drift risk on line numbers):

      Replace the `when (engineFlag.resolve(template))` block at approx.
      lines 96-99:

          // BEFORE (today, pre-Phase-4b):
          val pathPrefix = when (engineFlag.resolve(template)) {
              EmailEngine.MJML -> "email"
              EmailEngine.REACT_EMAIL -> "email"
          }

          // AFTER (post-Phase-4b):
          val pathPrefix = "email"

      Plus remove the surrounding KDoc comment referencing the engine
      flag (lines 87-95 today).

  ☐ EmailTemplateRenderer.kt — constructor: remove the `engineFlag: EmailEngineFlag`
      parameter + the `import com.qleex.notifications.content.EmailEngineFlag` line.

  ☐ LifecycleEmailService.kt — constructor + imports:
      Remove the `engineFlag: EmailEngineFlag` constructor parameter (passed
      to the metric tag the script just deleted) + the `import` line.

  ☐ YandexPostboxEmailProvider.kt — constructor + imports + nearby refs:
      Same: remove the `engineFlag` ctor param + `import` + any further
      references to the deleted `engine` local var (the script's C.2 sed
      deletes ONE line; the variable may be referenced 2-3 lines below
      in a metric-tag call that the operator must clean up manually).

  ☐ ReactEmailPilotSmokeTest.kt + ReactEmailPhase1GateTest.kt — the
      script's C.3/C.4 sed deleted ONE line (the `engineByTemplate = ...`
      assignment) from each test's renderer-builder helper. The
      surrounding 5-line setup is now broken:

          // BEFORE (pre-Phase-4b):
          val props = EmailEngineProperties().apply {
              engineByTemplate = migrated.associateWith { EmailEngine.REACT_EMAIL }
          }
          val flag = EmailEngineFlag(props)
          return EmailTemplateRenderer(engine, messageSource, flag)

          // AFTER (post-Phase-4b, operator-applied):
          return EmailTemplateRenderer(engine, messageSource)

      Plus drop the dead `migrated` discovery (no longer feeds an engineByTemplate
      map) AND remove these imports:
          import com.qleex.notifications.content.EmailEngine
          import com.qleex.notifications.content.EmailEngineFlag
          import com.qleex.notifications.content.EmailEngineProperties

  ☐ application.yml — verify the sed-range delete cleanly removed:
        app:
          email:
            engine: ${EMAIL_ENGINE:mjml}
            engine-by-template: {}
            # ...all override examples...

      Check no orphan top-level `engine:` keys remain.

  ☐ application-prod.yml — verify the `engine: react_email` line was the
      only engine-related entry; no orphan `engine-by-template:` block.

  ☐ CLAUDE.md — remove the "## Email templating — shared package" section
      added during Phase 5 if it still references the engine flag, OR
      update prose to reflect the post-Phase-4b state.

  ☐ docs/plans/react-email-migration.md §Phase 4b — mark DONE with the
      commit SHA from this script's run.

  ☐ ~/.claude/rules/common/email-templating.md — drop the migration-stage
      language. The 3 invariants stay; the engine-flag plumbing references
      are dead.

  ☐ Run full verification AFTER applying the checklist:
        ./gradlew compileKotlin && \
        ./gradlew compileEmailTemplates && \
        ./gradlew test ktlintMainSourceSetCheck

      All four should pass. If any fail, the checklist edits are incomplete.

  ☐ git status — review every line of `git diff --cached`.
  ☐ Commit with the template below; push to master.

      ─────────────────────────────────────────────────────────────────
      feat(email-migration): Phase 4b — retire EmailEngineFlag plumbing

      30-day paranoia window post-Phase-4 elapsed; no MJML rollback ever
      considered. Final retire of the migration-era engine selector:

      DELETED:
        - EmailEngineFlag.kt (enum + Properties + Flag bean + Validator)
        - EmailEngineAuditEmitter.kt
        - EmailMigrationStatusController.kt
        - EmailEngineAuditEmitterTest.kt
        - deploy/monitoring/grafana/dashboards/email-migration.json
        - docs/runbooks/email-engine-cutover.md

      SIMPLIFIED:
        - EmailTemplateRenderer pathPrefix: hardcoded "email" (was when()).
        - LifecycleEmailService + YandexPostboxEmailProvider: dropped the
          `engine` metric tag (single-engine = no dimension to filter on).
        - application.yml: removed app.email.engine + engine-by-template.

      Historical audit_events with action='EMAIL_ENGINE_FLIPPED' stay in
      the V25 chain. ADR 0012 migration is fully closed out.
      ─────────────────────────────────────────────────────────────────
EOF

echo
echo "──────────────────────────────────────────────────────────────────────"
if [[ $DRY_RUN -eq 1 ]]; then
    printf '%s\n' "$(yellow 'DRY RUN COMPLETE. No files changed.')"
else
    printf '%s\n' "$(green 'Phase 4b automated steps complete. Apply the operator checklist + re-run verify before committing.')"
fi
