#!/usr/bin/env bash
# check-email-no-utext.sh
#
# Guards MJML sources + react-email TSX sources against unsafe-by-default
# Thymeleaf `th:utext` (renders HTML-as-HTML without escaping). Any new
# th:utext usage MUST be reviewed: either the input is server-side
# pre-escaped (current pattern in gift-card-activated.mjml for the
# buyer's personalMessage), or it's an XSS surface.
#
# Phase 0 baseline (audit 2026-05-18): exactly ONE legitimate use at
#   src/main/resources/email-src/gift-card-activated.mjml:66
# Sanitised at LifecycleEmailService.kt:294-295 via HtmlUtils.htmlEscape()
# + \n→<br> conversion. The single use is allow-listed below.
#
# After Phase 3.6 migrates gift-card-activated to react-email (replacing
# th:utext with a split-on-newline React-native pattern), set
# ALLOWED_COUNT=0 below and the script becomes a strict zero-tolerance
# gate. ADR 0012 invariant #6.

set -euo pipefail

# Only check SOURCES, not compiled outputs (the build copies th:utext through
# verbatim, so counting sources + outputs double-counts the same invariant).
# The compiled artefact is the consequence; sources are the contract.
SEARCH_PATHS=(
  "src/main/resources/email-src"
  "src/main/resources/email-src-rx"
)

ALLOWED_COUNT=1
ALLOWED_FILE="src/main/resources/email-src/gift-card-activated.mjml"

TOTAL=0
LINES=""
for path in "${SEARCH_PATHS[@]}"; do
  if [ -d "$path" ]; then
    # `|| true` swallows grep's exit-1 on no-match — without it, set -o pipefail
    # would kill the script the moment a search path comes up clean.
    # Grep for `th:utext=` (with attribute-value `=`) NOT bare `th:utext` —
    # the latter would false-match KDoc / comments that mention the string
    # by name. Only actual attribute usage counts as "unsafe HTML".
    count=$( { grep -rn 'th:utext=' "$path" 2>/dev/null || true; } | wc -l | tr -d ' ')
    TOTAL=$(( TOTAL + count ))
    if [ "$count" -gt 0 ]; then
      LINES+=$( { grep -rn 'th:utext=' "$path" 2>/dev/null || true; } )$'\n'
    fi
  fi
done

if [ "$TOTAL" -ne "$ALLOWED_COUNT" ]; then
  echo "❌ Expected exactly $ALLOWED_COUNT th:utext usage(s) (allow-listed: $ALLOWED_FILE), found $TOTAL:" >&2
  echo "$LINES" >&2
  echo "" >&2
  echo "Each th:utext bypasses HTML escaping and risks XSS unless the input is" >&2
  echo "server-side sanitised. If you added a legitimate use, update ALLOWED_COUNT" >&2
  echo "+ ALLOWED_FILE in scripts/check-email-no-utext.sh and document the" >&2
  echo "sanitisation site in the call-site Kotlin." >&2
  echo "" >&2
  echo "If you migrated the allow-listed gift-card-activated.mjml to react-email," >&2
  echo "drop ALLOWED_COUNT to 0." >&2
  exit 1
fi

if ! echo "$LINES" | grep -q "$ALLOWED_FILE"; then
  echo "❌ The single allow-listed th:utext usage at $ALLOWED_FILE moved or vanished." >&2
  echo "Found:" >&2
  echo "$LINES" >&2
  exit 1
fi

echo "✅ th:utext usage = $TOTAL (allow-listed: $ALLOWED_FILE)"
