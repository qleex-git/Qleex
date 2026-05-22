#!/usr/bin/env bash
# phase4-mjml-retire.sh — ADR 0012 §Phase 4 automated MJML retire.
#
# WHEN TO RUN (all conditions, in order):
#   1. Phase 3 cutover commit is on master + deployed to prod
#      (app.email.engine: REACT_EMAIL in application-prod.yml).
#   2. 14 consecutive days of green `email-migration-soak-status`
#      Grafana panel.
#   3. Zero open GitHub issues tagged `email-render-regression`.
#   4. No active per-template MJML override
#      (`app.email.engine-by-template` map is empty in application-prod.yml).
#
# WHAT IT DOES (in order; each step `git`-tracked, reversible via reset):
#   A. PRECHECK — verifies git clean + engine flag + soak gate
#      (interactive confirmation for the 14-day soak signal).
#   B. FILE OPS — git rm MJML sources/outputs;
#      git mv `email-src-rx` → `email-src`, `templates/email-rx` → `templates/email`.
#   C. CODE EDITS — sed-patch the four Kotlin / JS files that reference the
#      `email-rx/` paths verbatim. Plan-recommended posture: KEEP the
#      EmailEngineFlag plumbing for 30 days post-retire as defence-in-depth
#      (one config-reload rollback if a latent MJML-shape bug surfaces).
#   D. NPM DEPS — drop `mjml` + `juice` from package.json + `npm install`.
#      `html-validate` stays (used by both engines).
#   E. DELETE OBSOLETE TESTS — MjmlVsReactEmailSemanticDiffTest.kt.
#   F. VERIFY — compileEmailTemplates + test + ktlint must all pass before
#      the script reports success. Any failure leaves the working tree
#      partially-applied; operator runs `git reset --hard HEAD` to recover.
#   G. OPERATOR CHECKLIST — prints the manual-review items that don't
#      automate cleanly (prose docs, Dependabot dismissal, plan-doc status).
#
# WHAT IT DOES NOT DO:
#   - Push or open a PR. Operator reviews `git status` + `git diff --cached`
#     manually after success, then commits + pushes.
#   - Touch the EmailEngineFlag / EmailEngineProperties / EmailEngineAuditEmitter
#     / EmailEngineStartupValidator plumbing. Plan recommends KEEPING them
#     30 days as paranoia; a separate `phase4b-engine-flag-retire.sh` script
#     (not yet written) handles that follow-up.
#
# USAGE:
#   ./deploy/scripts/phase4-mjml-retire.sh             # interactive, full run
#   ./deploy/scripts/phase4-mjml-retire.sh --dry-run   # show planned changes
#   ./deploy/scripts/phase4-mjml-retire.sh --skip-precheck   # dev only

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
            # Start at line 2 to skip the `#!` shebang (line 1 also matches
            # /^#/ but `s/^# //` doesn't apply to `#!` so the shebang would
            # leak as `!/usr/bin/env bash` without this exclusion).
            sed -n '2,/^set -euo/{ /^#/p; }' "$0" | sed 's/^# //; s/^#//'
            exit 0 ;;
        *)
            echo "Unknown flag: $arg" >&2
            echo "Use --help for usage." >&2
            exit 2 ;;
    esac
done

# Reach the repo root regardless of where the script was invoked from.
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

# `op` wraps any state-changing command — emits [DRY] vs [RUN] prefix and
# honors --dry-run. Use it for every git/sed/rm/mv/npm invocation below.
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
    warn "Precheck SKIPPED (--skip-precheck)."
    warn "Use this ONLY when developing the script itself. Never in a real Phase 4 run."
else
    # A.1 — git working tree clean
    if ! git diff --quiet || ! git diff --cached --quiet; then
        fail "Git working tree is NOT clean. Commit or stash uncommitted changes first."
        echo
        git status --short | head -10 >&2
        exit 1
    fi
    pass "Git working tree clean."

    # A.2 — engine flag is REACT_EMAIL in application-prod.yml (Phase 3 cutover landed)
    # Parse pipeline strips: leading whitespace, key+colon, trailing inline
    # comments (`# cutover`), surrounding quotes (both " and '), and remaining
    # whitespace. Tolerant of `engine: react_email`, `engine: "react_email"`,
    # `engine: 'react_email'`, `engine: react_email  # cutover` — all valid
    # YAML forms operators commonly write.
    PROD_ENGINE=$(grep -E '^[[:space:]]*engine:' src/main/resources/application-prod.yml 2>/dev/null \
        | head -1 \
        | awk -F': ' '{print $2}' \
        | sed 's/#.*//' \
        | tr -d ' "'"'" \
        || echo "")
    if [[ "$PROD_ENGINE" == "react_email" || "$PROD_ENGINE" == "REACT_EMAIL" ]]; then
        pass "application-prod.yml engine: $PROD_ENGINE (Phase 3 cutover landed)."
    elif [[ -z "$PROD_ENGINE" ]]; then
        fail "application-prod.yml has NO 'engine:' key — Phase 3 cutover NOT landed yet. Phase 4 cannot proceed."
        exit 1
    else
        fail "application-prod.yml engine: $PROD_ENGINE — expected react_email (Phase 3 cutover NOT landed)."
        exit 1
    fi

    # A.3 — no MJML per-template override active
    if grep -nE '^\s+[a-z0-9-]+:\s*mjml\s*$' src/main/resources/application-prod.yml 2>/dev/null; then
        fail "application-prod.yml has per-template MJML overrides active. Retire would orphan those overrides. Re-run after they are flipped to REACT_EMAIL or removed."
        exit 1
    fi
    pass "No per-template MJML overrides active in application-prod.yml."

    # A.4 — react-email tree exists and is non-trivial (basic smell test)
    if [[ ! -d src/main/resources/email-src-rx ]]; then
        fail "src/main/resources/email-src-rx/ does NOT exist. Phase 3 was not completed; nothing to retire."
        exit 1
    fi
    RX_TEMPLATE_COUNT=$(find src/main/resources/email-src-rx -maxdepth 1 -name "*.tsx" 2>/dev/null | wc -l | tr -d ' ')
    if [[ "$RX_TEMPLATE_COUNT" -lt 30 ]]; then
        fail "src/main/resources/email-src-rx/ has only $RX_TEMPLATE_COUNT .tsx files — expected ≥ 30 (34 active templates as of Phase 3.6). Retire aborted."
        exit 1
    fi
    pass "src/main/resources/email-src-rx/ has $RX_TEMPLATE_COUNT .tsx files."

    RX_HTML_COUNT=$(find src/main/resources/templates/email-rx -maxdepth 1 -name "*.html" 2>/dev/null | wc -l | tr -d ' ')
    if [[ "$RX_HTML_COUNT" -ne "$RX_TEMPLATE_COUNT" ]]; then
        fail "templates/email-rx/ has $RX_HTML_COUNT compiled HTML files, expected $RX_TEMPLATE_COUNT. Re-run compileEmailTemplates first."
        exit 1
    fi
    pass "templates/email-rx/ has $RX_HTML_COUNT compiled HTML files (matches source count)."

    # A.5 — interactive 14-day soak confirmation
    if [[ $DRY_RUN -eq 0 ]]; then
        echo
        echo "  $(yellow 'PHASE 4 GATE') — 14-day automated soak signal:"
        echo "    □ Grafana panel 'email-migration-soak-status' shows 14 consecutive green days."
        echo "    □ Zero open GitHub issues with the 'email-render-regression' label."
        echo "    □ No per-template engine override active in any environment."
        echo
        read -p "  Confirm all above are TRUE [yes/N]: " soak_ok
        if [[ "$soak_ok" != "yes" ]]; then
            fail "Operator did not confirm — aborting."
            exit 1
        fi
        pass "Operator confirmed 14-day soak signal."
    else
        warn "[DRY] would prompt for 14-day soak confirmation."
    fi
fi

# ───── B. FILE OPS ──────────────────────────────────────────────────────
section "B. FILE OPS"

op "git rm -r --quiet src/main/resources/email-src/"
op "git rm -r --quiet src/main/resources/templates/email/"
op "git mv src/main/resources/email-src-rx src/main/resources/email-src"
op "git mv src/main/resources/templates/email-rx src/main/resources/templates/email"

# ───── C. CODE EDITS ────────────────────────────────────────────────────
section "C. CODE EDITS"

# C.1 — EmailTemplateRenderer.kt: directory path returned for REACT_EMAIL
#       changes from "email-rx" → "email" (the post-rename steady state).
op "sed -i.bak 's|EmailEngine.REACT_EMAIL -> \"email-rx\"|EmailEngine.REACT_EMAIL -> \"email\"|' src/main/kotlin/com/qleex/notifications/content/EmailTemplateRenderer.kt"

# C.2 — EmailTemplateConfig.kt: drop the email-rx/* resolvable pattern.
#       Both `email/*` and `email-rx/*` are listed today; post-retire only
#       `email/*` survives (the rename absorbed the second).
#
#       Note: `*` in `email/*` IS a regex quantifier in BRE / ERE (matches
#       zero-or-more `/`). The literal-asterisk match in the Kotlin source
#       requires escaping the `*` in the sed pattern. Without the backslash
#       sed silently no-ops + leaves the file unchanged + the operator
#       reviews a clean diff. Pinned by review-fix HIGH-1 of the script's
#       2026-05-18 audit.
op "sed -i.bak 's|setOf(\"email/\\*\", \"email-rx/\\*\")|setOf(\"email/\\*\")|' src/main/kotlin/com/qleex/notifications/content/EmailTemplateConfig.kt"

# C.3 — EmailEngineFlag.kt: classpath marker check looks for `templates/email-rx/`
#       to verify the directory exists before booting with REACT_EMAIL. After
#       the rename, the directory is `templates/email/` — but at that point
#       MJML is gone and the classpath marker check is moot (REACT_EMAIL is
#       the only engine). Plan recommends KEEPING the flag for 30d paranoia;
#       this script just updates the path so the validator stops looking for
#       a non-existent directory.
op "sed -i.bak 's|templates/email-rx/|templates/email/|g' src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt"

# C.4 — scripts/build-email-templates.js: rewire SRC_DIR_RX + OUT_DIR_RX
#       constants to the renamed paths. After step B, the original
#       `email-src-rx/` and `templates/email-rx/` directories don't exist;
#       the build script's `listTopLevelTsx(SRC_DIR_RX)` would silently
#       return `[]` and compileEmailTemplates would produce ZERO output
#       (review-fix HIGH-2 of the 2026-05-18 audit).
#
#       Strategy: point both _RX constants at the same paths as the non-_RX
#       constants. After this sed, `listTopLevelMjml(SRC_DIR)` finds 0
#       .mjml files (rename absorbed them) and silently no-ops; the .tsx
#       pipeline reads from the same dir and works correctly. The `mjml`/
#       `juice` lazy-require in build-email-templates.js (pre-Phase-4 prep
#       commit) ensures the missing packages don't crash module-load.
#
#       The .mjml branch's compileOne() function stays in the source as
#       dead-but-harmless code — Phase 4b retire cleans it up along with
#       EmailEngineFlag plumbing. Avoiding multi-line JS edits via sed here
#       reduces the risk of partial-edit corruption.
op "sed -i.bak \"s|'src/main/resources/email-src-rx'|'src/main/resources/email-src'|\" scripts/build-email-templates.js"
op "sed -i.bak \"s|'src/main/resources/templates/email-rx'|'src/main/resources/templates/email'|\" scripts/build-email-templates.js"

# C.5 — Tests: 4 files hard-code `rxOutputDir = File("src/main/resources/templates/email-rx")`.
#       After step B's rename, those paths no longer exist → tests fail with
#       FileNotFoundException-style errors. Repoint each to the post-rename path.
#       (Added 2026-05-22 — dry-run revealed these were missed by the original
#       5 sed patches above.)
op "sed -i.bak 's|src/main/resources/templates/email-rx|src/main/resources/templates/email|g' src/test/kotlin/com/qleex/notifications/content/ReactEmailPhase1GateTest.kt"
op "sed -i.bak 's|src/main/resources/templates/email-rx|src/main/resources/templates/email|g' src/test/kotlin/com/qleex/notifications/content/ReactEmailPilotSmokeTest.kt"
op "sed -i.bak 's|src/main/resources/templates/email-rx|src/main/resources/templates/email|g' src/test/kotlin/com/qleex/notifications/content/OutlookButtonHasVmlFallbackTest.kt"
op "sed -i.bak 's|src/main/resources/templates/email-rx|src/main/resources/templates/email|g' src/test/kotlin/com/qleex/notifications/content/EmailHeadDarkModeTest.kt"

# C.6 — Helper scripts: check-email-size-cap iterates BOTH email/ + email-rx/
#       directories. Post-rename only email/ exists; the loop should iterate
#       email/ alone. check-email-no-utext scans email-src-rx (the soon-to-be-
#       renamed source tree) — needs to point at the renamed email-src/ path.
op "sed -i.bak 's|\"src/main/resources/templates/email\" \"src/main/resources/templates/email-rx\"|\"src/main/resources/templates/email\"|' scripts/check-email-size-cap.sh"
op "sed -i.bak 's|\"src/main/resources/email-src-rx\"|\"src/main/resources/email-src\"|' scripts/check-email-no-utext.sh"

# C.7 — application.yml — line 173 has a doc-comment referencing the legacy
#       email-rx/ path. Cosmetic but worth aligning so future readers don't
#       chase a non-existent directory.
op "sed -i.bak 's|classpath:/templates/email-rx/|classpath:/templates/email/|' src/main/resources/application.yml"

# C.7b — preview-render-thymeleaf.mjs (dev tool) reads from email-rx/ for the
#        Phase 1.x preview rendering. After Phase 4 it should read from the
#        renamed email/ path — otherwise the dev tool breaks when an engineer
#        tries to preview a template.
op "sed -i.bak \"s|'src/main/resources/templates/email-rx'|'src/main/resources/templates/email'|\" scripts/preview-render-thymeleaf.mjs"

# C.8 — Remove the .bak files sed created (Linux + macOS sed both need this
#       for in-place edits without losing portability).
op "rm -f src/main/kotlin/com/qleex/notifications/content/EmailTemplateRenderer.kt.bak"
op "rm -f src/main/kotlin/com/qleex/notifications/content/EmailTemplateConfig.kt.bak"
op "rm -f src/main/kotlin/com/qleex/notifications/content/EmailEngineFlag.kt.bak"
op "rm -f scripts/build-email-templates.js.bak"
op "rm -f src/test/kotlin/com/qleex/notifications/content/ReactEmailPhase1GateTest.kt.bak"
op "rm -f src/test/kotlin/com/qleex/notifications/content/ReactEmailPilotSmokeTest.kt.bak"
op "rm -f src/test/kotlin/com/qleex/notifications/content/OutlookButtonHasVmlFallbackTest.kt.bak"
op "rm -f src/test/kotlin/com/qleex/notifications/content/EmailHeadDarkModeTest.kt.bak"
op "rm -f scripts/check-email-size-cap.sh.bak"
op "rm -f scripts/check-email-no-utext.sh.bak"
op "rm -f src/main/resources/application.yml.bak"
op "rm -f scripts/preview-render-thymeleaf.mjs.bak"

# ───── D. NPM DEPS ──────────────────────────────────────────────────────
section "D. NPM DEPS"

# Use a small node one-liner — safer than sed for JSON shapes (preserves
# unrelated keys, handles trailing-comma edge cases that sed misses).
NODE_PATCH='
const fs = require("fs");
const pkg = JSON.parse(fs.readFileSync("package.json", "utf8"));
delete pkg.dependencies.mjml;
delete pkg.dependencies.juice;
fs.writeFileSync("package.json", JSON.stringify(pkg, null, 2) + "\n");
'
op "node -e '$NODE_PATCH'"
op "npm install"

# ───── E. DELETE OBSOLETE TESTS ─────────────────────────────────────────
section "E. DELETE OBSOLETE TESTS"

op "git rm --quiet src/test/kotlin/com/qleex/notifications/content/MjmlVsReactEmailSemanticDiffTest.kt"

# ───── F. VERIFY ────────────────────────────────────────────────────────
section "F. VERIFY"

if [[ $SKIP_VERIFY -eq 1 ]]; then
    warn "Verification SKIPPED (--skip-verify). Operator MUST run \`./gradlew compileEmailTemplates && ./gradlew test ktlintMainSourceSetCheck\` manually before committing."
elif [[ $DRY_RUN -eq 1 ]]; then
    warn "[DRY] would run: ./gradlew compileEmailTemplates && ./gradlew test ktlintMainSourceSetCheck"
else
    pass "Running compileEmailTemplates + test + ktlint..."
    ./gradlew compileEmailTemplates >/dev/null 2>&1 || {
        fail "compileEmailTemplates FAILED after retire. Working tree is in a partially-retired state. Run \`git reset --hard HEAD\` to revert."
        exit 1
    }
    ./gradlew test ktlintMainSourceSetCheck >/dev/null 2>&1 || {
        fail "test + ktlint FAILED after retire. Working tree is in a partially-retired state. Run \`git reset --hard HEAD\` to revert."
        exit 1
    }
    pass "compileEmailTemplates + test + ktlint all green."
fi

# ───── G. OPERATOR CHECKLIST ────────────────────────────────────────────
section "G. OPERATOR CHECKLIST (manual review before commit)"

cat <<'EOF'
  ☐ build-email-templates.js — the .mjml branch's compileOne() function +
      the lazy-load mjml/juice requires + the listTopLevelMjml() loop are
      now DEAD CODE (rename absorbed the .mjml source dir; no .mjml files
      to find). The retire script automatically rewired the SRC_DIR_RX +
      OUT_DIR_RX path constants. Optional cleanup: remove the dead .mjml
      pipeline code surgically. Defer to Phase 4b alongside the
      EmailEngineFlag plumbing removal — keeping the dead code 30 days
      preserves the ability to flip back to MJML via a `git revert` of
      Phase 4 + repopulating email-src/ from history.

  ☐ CLAUDE.md — search for "MJML" mentions + replace with "react-email" in
      doc-level prose. Update the "## TEMP — Infra ops run from Windows"
      section's removal condition if Phase 4 closeout coincides.

  ☐ deploy/scripts/preview-rx-pilots.sh — Phase 1.5 GATE helper. Post-retire
      it's vestigial (no MJML branch to test against, no per-template engine
      override needed). Consider `git rm` after Phase 4, OR keep as a generic
      preview-server helper after renaming/simplifying. Decision deferred to
      operator. Comments still reference `email-rx-phase1-gate.md` (the
      gate runbook); fine — runbook is also closed by then.

  ☐ ~/.claude/rules/common/email-templating.md — update the migration-stage
      language. "MJML" mentions become "the legacy MJML toolchain (retired
      <today's date>)" for forensics; "react-email" becomes the canonical
      engine name.

  ☐ docs/plans/email-system.md — if present, replace MJML references with
      react-email and update the Phase-4-done status.

  ☐ docs/plans/react-email-migration.md §Phase 4 — mark DONE with the SHA
      of the commit this script produced.

  ☐ Dependabot alerts:
      - mjml@4.15.3 path-traversal (CVE-2025-?) — dismiss with reason
        "fixed_via_react_email_migration".
      - html-minifier@4.0.0 ReDoS — dismiss with the same reason.
      Both surfaces are gone from package.json after this script runs;
      Dependabot may auto-close on the next scan or require manual dismiss.

  ☐ Schedule the 30-day follow-up:
      Phase 4b — retire EmailEngineFlag + EmailEngineProperties + EmailEngineAuditEmitter +
      EmailEngineStartupValidator. The plumbing kept for paranoia is removable
      once no rollback to MJML is plausible. Calendar reminder: +30 days from
      this script's run.

  ☐ Commit message template:
      ────────────────────────────────────────────────────────────────
      feat(email-migration): Phase 4 — retire MJML (ADR 0012 closeout)

      14-day soak gate green; Phase 3 cutover stable. Retire:
      - src/main/resources/email-src/ (34 .mjml + 3 partials)
      - src/main/resources/templates/email/ (34 .html MJML output)
      - MjmlVsReactEmailSemanticDiffTest
      - mjml + juice from package.json

      Rename:
      - email-src-rx/ → email-src/
      - templates/email-rx/ → templates/email/

      EmailEngineFlag + EmailEngineProperties + EmailEngineAuditEmitter +
      EmailEngineStartupValidator kept as paranoia for 30 days per plan
      §Phase 4 recommendation; Phase 4b removes them.
      ────────────────────────────────────────────────────────────────

  ☐ git status — review every line of `git diff --cached`. Especially:
      - The four sed-touched Kotlin files.
      - package.json + package-lock.json after npm install.
      - The directory renames showing as 100% similarity (git's similarity
        threshold for rename detection).

  ☐ git commit + push origin master (per direct-push-authorized.md;
      no PR review on personal repos).
EOF

echo
echo "──────────────────────────────────────────────────────────────────────"
if [[ $DRY_RUN -eq 1 ]]; then
    printf '%s\n' "$(yellow 'DRY RUN COMPLETE. No files changed. Re-run without --dry-run to apply.')"
else
    printf '%s\n' "$(green 'Phase 4 retire COMPLETE. Review checklist above, then commit + push.')"
fi
