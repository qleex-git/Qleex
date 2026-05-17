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
# Allow-list is matched against the DOMAIN PORTION only (post-`@`) so
# `attacker@test-domain.com` cannot slip past via the `test.` pattern.
echo "→ Checking for non-fixture emails..."
SUSPICIOUS_EMAILS=$(grep -roE '[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-z]{2,}' "$SNAPSHOT_DIR" 2>/dev/null \
  | sed -E 's/.*@//' \
  | grep -vE '^(qleex\.com|example\.com|test\.[a-z][a-z0-9.-]*|localhost)$' \
  | sort -u || true)
if [ -n "$SUSPICIOUS_EMAILS" ]; then
  echo "❌ Found email domains outside qleex.com / example.com / test.* allow-list:" >&2
  echo "$SUSPICIOUS_EMAILS" >&2
  EXIT=1
fi

# 3. 16-digit card-shape numbers — bounded by non-digit on both sides so
# legitimate long numeric IDs (e.g., booking-ID 20260518001234567) don't
# false-positive.
echo "→ Checking for 16-digit card-shape numbers..."
if grep -rEo '(^|[^0-9])[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{4}([^0-9]|$)|(^|[^0-9])[0-9]{16}([^0-9]|$)' "$SNAPSHOT_DIR" 2>/dev/null; then
  echo "❌ Found 16-digit card-shaped number. Card data must never appear in snapshots." >&2
  EXIT=1
fi

# 4. Real-looking UUIDs (excluding the documented fixture seed all-zeros pattern).
# Warn-only — react-email migration may legitimately introduce new deterministic
# fixture UUIDs. Output goes to stderr so it surfaces as a GitHub Actions
# annotation rather than blending into stdout build noise.
echo "→ Checking for non-fixture UUIDs..."
SUSPICIOUS_UUIDS=$(grep -rohE '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}' "$SNAPSHOT_DIR" 2>/dev/null \
  | grep -vE '^00000000-' \
  | sort -u || true)
if [ -n "$SUSPICIOUS_UUIDS" ]; then
  echo "::warning::Email snapshots contain UUIDs that aren't the fixture seed (00000000-...)" >&2
  echo "$SUSPICIOUS_UUIDS" >&2
  echo "If intentional, extend the allow-list regex in this script. If not, replace with the fixture seed." >&2
fi

if [ $EXIT -eq 0 ]; then
  echo "✅ Email snapshots clean — no PII candidates detected."
fi

exit $EXIT
