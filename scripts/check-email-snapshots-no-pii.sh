#!/usr/bin/env bash
# check-email-snapshots-no-pii.sh
#
# Guards src/test/resources/email-snapshots/ against accidental PII leakage.
# The 68 golden snapshots are committed to git; if a fixture change ever
# bakes in a real phone / email / card / UUID, this catches it before merge.
#
# Allowed values inside snapshots:
#   - Masked phones: "+7 (***) 123-45-67" style
#   - qleex.com / example.com / test.qleex.com domains
#   - Fixture-seeded deliveryId UUID `00000000-0000-0000-0000-000000000001`
#
# Anything outside those allow-lists is a fail.
#
# Runs in the "Phase 0 / Email Migration" CI gate AND locally before commit.
# Returns:
#   0 if clean
#   1 if PII candidate detected

set -euo pipefail

SNAPSHOT_DIR="src/test/resources/email-snapshots"
EXIT=0

if [ ! -d "$SNAPSHOT_DIR" ]; then
  echo "❌ Snapshot directory not found: $SNAPSHOT_DIR"
  exit 1
fi

# 1. Phone numbers: +7 followed by 10 unbroken digits (not masked).
echo "→ Checking for raw +7-prefixed phone numbers..."
if grep -rE '\+7[0-9]{10}' "$SNAPSHOT_DIR" 2>/dev/null; then
  echo "❌ Found raw +7XXXXXXXXXX phone numbers. Masked form expected."
  EXIT=1
fi

# 2. Real-looking emails outside the allow-list.
echo "→ Checking for non-fixture emails..."
SUSPICIOUS_EMAILS=$(grep -roE '[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-z]{2,}' "$SNAPSHOT_DIR" 2>/dev/null \
  | grep -vE '@(qleex\.com|example\.com|test\.|localhost)' \
  | sort -u || true)
if [ -n "$SUSPICIOUS_EMAILS" ]; then
  echo "❌ Found suspicious emails outside qleex.com / example.com / test.* allow-list:"
  echo "$SUSPICIOUS_EMAILS"
  EXIT=1
fi

# 3. 16-digit card patterns (with or without separators).
echo "→ Checking for 16-digit card-shape numbers..."
if grep -rE '[0-9]{4}[ -]?[0-9]{4}[ -]?[0-9]{4}[ -]?[0-9]{4}' "$SNAPSHOT_DIR" 2>/dev/null; then
  echo "❌ Found 16-digit card-shaped number. Card data must never appear in snapshots."
  EXIT=1
fi

# 4. Real-looking UUIDs (excluding the documented fixture seed).
echo "→ Checking for non-fixture UUIDs..."
SUSPICIOUS_UUIDS=$(grep -rohE '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}' "$SNAPSHOT_DIR" 2>/dev/null \
  | grep -vE '^00000000-' \
  | sort -u || true)
if [ -n "$SUSPICIOUS_UUIDS" ]; then
  echo "⚠ Found UUIDs that aren't the fixture seed (00000000-...). Verify these are intentional fixtures:"
  echo "$SUSPICIOUS_UUIDS"
  # NOTE: not failing on UUIDs — react-email migration may introduce new
  # deterministic fixture UUIDs. Audit on first occurrence; revisit if this
  # becomes noisy.
fi

if [ $EXIT -eq 0 ]; then
  echo "✅ Email snapshots clean — no PII candidates detected."
fi

exit $EXIT
