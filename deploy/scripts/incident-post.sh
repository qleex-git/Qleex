#!/usr/bin/env bash
# shellcheck disable=SC2317  # 'usage' invoked via case-statement
set -euo pipefail

# incident-post.sh — file a status-page incident from the command line.
#
# Wraps `gh issue create` against the qleex-status (Upptime) repo with
# the labels Upptime expects to render an issue as a public incident.
#
# Usage:
#   incident-post.sh --severity SEV --title "T" --services "S1,S2" --message "M"
#
# Severities: minor | major | critical
# Services: comma-separated list matching the names in .upptimerc.yml
#
# Requires:
#   - gh CLI authenticated (gh auth status)
#   - QLEEX_STATUS_REPO env var (default: qleex-git/qleex-status)

REPO="${QLEEX_STATUS_REPO:-qleex-git/qleex-status}"
SEVERITY=""
TITLE=""
SERVICES=""
MESSAGE=""

usage() {
  sed -n '4,17p' "$0" | sed 's/^# \?//'
  exit "${1:-0}"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --severity) SEVERITY="$2";  shift 2 ;;
    --title)    TITLE="$2";     shift 2 ;;
    --services) SERVICES="$2";  shift 2 ;;
    --message)  MESSAGE="$2";   shift 2 ;;
    -h|--help)  usage 0 ;;
    *) echo "Unknown arg: $1" >&2; usage 2 >&2 ;;
  esac
done

# Validation
[[ -n "$SEVERITY" ]] || { echo "--severity required" >&2; exit 2; }
[[ -n "$TITLE"    ]] || { echo "--title required"    >&2; exit 2; }
[[ -n "$SERVICES" ]] || { echo "--services required" >&2; exit 2; }
[[ -n "$MESSAGE"  ]] || { echo "--message required"  >&2; exit 2; }

case "$SEVERITY" in
  minor|major|critical) ;;
  *) echo "--severity must be minor|major|critical (got: $SEVERITY)" >&2; exit 2 ;;
esac

# Build labels: `incident` + severity + each service as a label.
# Upptime requires `incident` label to render on the public page.
LABELS="incident,severity:$SEVERITY"
IFS=',' read -ra SERVICE_ARR <<< "$SERVICES"
for s in "${SERVICE_ARR[@]}"; do
  trimmed=$(echo "$s" | xargs)
  LABELS+=",service:$trimmed"
done

BODY=$(cat <<EOF
**Severity**: $SEVERITY
**Affected services**: $SERVICES

$MESSAGE

---
_Posted via incident-post.sh by $(whoami)@$(hostname) at $(date -u +%Y-%m-%dT%H:%M:%SZ)._
EOF
)

echo "Filing incident in $REPO..." >&2
issue_url=$(gh issue create \
  --repo "$REPO" \
  --title "$TITLE" \
  --body "$BODY" \
  --label "$LABELS")

echo "$issue_url"
