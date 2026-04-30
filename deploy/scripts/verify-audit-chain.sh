#!/usr/bin/env bash
set -euo pipefail

# verify-audit-chain.sh — forensic CLI wrapper for AuditHashVerifier.
#
# Same SQL the weekly @Scheduled verifier runs (AuditRepository.findTamperedEvents),
# packaged for ad-hoc ops invocation. Use when:
#   - audit_chain_tampered alert fires and you want to re-run the
#     check immediately instead of waiting for the next Sunday cron.
#   - Investigating a specific row's chain link.
#   - Verifying the chain after a manual ops-bypass write.
#
# Usage:
#   verify-audit-chain.sh [--limit N] [--id UUID] [--quiet]
#
# Options:
#   --limit N    Print at most N tampered rows. Default: 50.
#   --id UUID    Verify only the chain segment around a single row
#                (this row + 5 before + 5 after by seq_num).
#   --quiet      Exit-code-only output (0=clean, 1=tampered, 2=error).
#
# Auth:
#   $DATABASE_URL — psql connection string. Format:
#     postgres://user:pass@host:port/dbname?sslmode=require
#
# Exit codes:
#   0 — chain clean
#   1 — at least one tampered row found
#   2 — connection / SQL error

LIMIT=50
TARGET_ID=
QUIET=0

usage() {
  sed -n '4,25p' "$0" | sed 's/^# \?//'
  exit "${1:-0}"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --limit)   LIMIT="$2";       shift 2 ;;
    --id)      TARGET_ID="$2";   shift 2 ;;
    --quiet)   QUIET=1;          shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown arg: $1" >&2; usage 2 >&2 ;;
  esac
done

[[ -n "${DATABASE_URL:-}" ]] || { echo "DATABASE_URL not set" >&2; exit 2; }
command -v psql >/dev/null 2>&1 || { echo "psql not in PATH" >&2; exit 2; }

# Bit-exact mirror of AuditRepository.findTamperedEvents (post-V26).
# Refactored as a CTE returning columns suitable for human reading.
SQL_FULL=$(cat <<'SQL'
WITH ordered AS (
  SELECT id, seq_num, created_at, actor_id, action, metadata,
         prev_hash AS stored_prev_hash,
         current_hash AS stored_current_hash,
         LAG(current_hash) OVER (ORDER BY seq_num ASC) AS expected_prev_hash
    FROM audit_events
),
recomputed AS (
  SELECT id, seq_num, action,
         stored_prev_hash, stored_current_hash,
         COALESCE(expected_prev_hash, repeat('0', 64)) AS expected_prev_hash,
         encode(
           digest(
             canonical_audit_payload(
               id, created_at, actor_id, action, metadata,
               COALESCE(expected_prev_hash, repeat('0', 64))
             ),
             'sha256'
           ),
           'hex'
         ) AS expected_current_hash
    FROM ordered
)
SELECT seq_num, id::text, action,
       stored_current_hash <> expected_current_hash AS hash_mismatch,
       stored_prev_hash    <> expected_prev_hash    AS prev_link_broken,
       stored_current_hash, expected_current_hash,
       stored_prev_hash, expected_prev_hash
  FROM recomputed
 WHERE stored_current_hash IS DISTINCT FROM expected_current_hash
    OR stored_prev_hash    IS DISTINCT FROM expected_prev_hash
 ORDER BY seq_num ASC
SQL
)

if [[ -n "$TARGET_ID" ]]; then
  # Scope to ±5 rows by seq_num around the target id.
  SQL=$(cat <<SQL
WITH target AS (SELECT seq_num FROM audit_events WHERE id = '$TARGET_ID'::uuid)
$SQL_FULL
   AND seq_num BETWEEN
     (SELECT seq_num - 5 FROM target) AND
     (SELECT seq_num + 5 FROM target)
SQL
)
else
  SQL="$SQL_FULL LIMIT $LIMIT"
fi

# Run, count rows, decide exit.
TMP=$(mktemp)
trap 'rm -f "$TMP"' EXIT

if ! psql "$DATABASE_URL" -At -c "$SQL" > "$TMP" 2>&1; then
  echo "psql failed:" >&2
  cat "$TMP" >&2
  exit 2
fi

ROWS=$(wc -l < "$TMP" | tr -d ' ')

if [[ "$ROWS" = "0" ]]; then
  [[ "$QUIET" = "1" ]] || echo "[verify-audit-chain] OK — chain is clean (verifier scope: ${TARGET_ID:-all})"
  exit 0
fi

if [[ "$QUIET" = "1" ]]; then
  exit 1
fi

echo "[verify-audit-chain] TAMPER DETECTED — $ROWS row(s):"
echo
printf '%-8s | %-36s | %-30s | %-12s | %-15s\n' \
  "seq_num" "id" "action" "hash_mismatch" "prev_link_broken"
echo "---------+--------------------------------------+--------------------------------+--------------+----------------"
awk -F '|' '{ printf "%-8s | %-36s | %-30s | %-12s | %-15s\n", $1, $2, substr($3,1,30), $4, $5 }' "$TMP"
echo
echo "Full diagnostic detail (stored vs expected hashes) — query:"
echo "  psql \$DATABASE_URL -c \"<see verify-audit-chain.sh SQL_FULL>\""
echo
echo "Recovery: docs/runbooks/audit-chain-failover.md"
exit 1
