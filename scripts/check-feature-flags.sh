#!/usr/bin/env bash
# W3.9 part 5 — stale-flag CI guard.
#
# Compares feature-flag references in code (`flags.isEnabled("X")` or
# `flags.variant("X")`) against the inventory table in
# `docs/feature-flags.md`. Fails CI if either side has a flag the
# other doesn't know about.
#
# Two failure modes:
#   1. UNKNOWN flag — used in code but missing from the inventory
#      table. Either the docs need updating, or the call site is using
#      a typo'd flag name that will silently default forever.
#   2. STALE flag — listed in the inventory but no code reference.
#      Either the flag is dead and should be removed, or the call
#      site got renamed/deleted without doc cleanup.
#
# Wire-format: invoked from .github/workflows/backend-ci.yml. Run
# locally with `bash scripts/check-feature-flags.sh`.
#
# Exit codes:
#   0 — all flags reconciled
#   1 — unknown or stale flag found
#   2 — script error (missing files, malformed inventory)

set -euo pipefail

DOCS_FILE="docs/feature-flags.md"
SOURCE_DIR="src/main/kotlin"

if [[ ! -f "$DOCS_FILE" ]]; then
  echo "::error::Inventory file not found: $DOCS_FILE" >&2
  exit 2
fi
if [[ ! -d "$SOURCE_DIR" ]]; then
  echo "::error::Source dir not found: $SOURCE_DIR" >&2
  exit 2
fi

# 1. Extract flag names referenced in code:
#    flags.isEnabled("X", ...) | flags.variant("X", ...)
# Match the literal string argument; restricting to the first arg avoids
# false positives on calls like `isEnabled(someVar)` (those can't be
# statically reconciled and surface in code review instead).
#
# Two-stage:
#   a. Line-level grep for the call pattern.
#   b. Strip KDoc lines (leading `* `) before extracting the flag name —
#      example calls in documentation blocks must not pollute the
#      inventory check.
CODE_FLAGS=$(grep -RhE \
  '(featureFlags|flags)\.(isEnabled|variant)\("[a-zA-Z0-9._-]+"' \
  --include='*.kt' \
  "$SOURCE_DIR" 2>/dev/null \
  | grep -vE '^\s*\*' \
  | sed -E 's/.*(featureFlags|flags)\.(isEnabled|variant)\("([^"]+)".*/\3/' \
  | sort -u || true)

# 2. Extract flag names from the inventory table only — markdown rows
#    under the `## Flag inventory` heading. Other tables (e.g. the API
#    naming-convention illustration) use the same `| `X` |` shape but
#    don't list operational flags.
DOC_FLAGS=$(awk '
  /^## Flag inventory[[:space:]]*$/ { in_inv = 1; next }
  /^## / && in_inv { in_inv = 0 }
  in_inv && /^\| `[^`]+`/ {
    # First column between the first pair of backticks.
    match($0, /`[^`]+`/)
    if (RSTART > 0) {
      flag = substr($0, RSTART + 1, RLENGTH - 2)
      print flag
    }
  }
' "$DOCS_FILE" | sort -u)

# 3. Compare.
UNKNOWN=$(comm -23 <(echo "$CODE_FLAGS") <(echo "$DOC_FLAGS") | grep -v '^$' || true)
STALE=$(comm -13 <(echo "$CODE_FLAGS") <(echo "$DOC_FLAGS") | grep -v '^$' || true)

EXIT=0
if [[ -n "$UNKNOWN" ]]; then
  echo "::error::Unknown feature flags (used in code, missing from $DOCS_FILE inventory):" >&2
  while IFS= read -r flag; do
    echo "  - $flag" >&2
  done <<<"$UNKNOWN"
  echo "" >&2
  echo "Action: add a row to the inventory table in $DOCS_FILE." >&2
  EXIT=1
fi

if [[ -n "$STALE" ]]; then
  echo "::error::Stale feature flags (in inventory, no code reference):" >&2
  while IFS= read -r flag; do
    echo "  - $flag" >&2
  done <<<"$STALE"
  echo "" >&2
  echo "Action: remove the row from $DOCS_FILE — or fix the call site if renamed." >&2
  EXIT=1
fi

if [[ $EXIT -eq 0 ]]; then
  COUNT=$(echo "$CODE_FLAGS" | grep -cv '^$' || true)
  echo "Feature flags OK ($COUNT references reconciled with $DOCS_FILE)."
fi

exit $EXIT
