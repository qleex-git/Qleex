#!/usr/bin/env bash
# preview-rx-pilots.sh
#
# ADR 0012 Phase 1.5 helper — starts the backend with REACT_EMAIL forced for
# the 3 pilot templates (otp-login, booking-confirmed, reminder-1h), waits
# for it to be ready, and prints the 6 preview URLs (3 templates × 2 locales).
#
# The backend stays running in the foreground; Ctrl-C kills it. Use this for
# the manual cross-client GATE matrix (docs/runbooks/email-rx-phase1-gate.md).
#
# Pre-requisites:
#  - docker-compose up -d (Postgres on :5433)
#  - JDK 25
#  - Browser of choice for the preview URLs
#
# Why a separate script: setting these per-template engine overrides via
# `--args=` to gradle bootRun is verbose + the 9 flag combinations are
# easy to typo. This script encapsulates them.

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$REPO_ROOT"

PILOTS=("otp-login" "booking-confirmed" "reminder-24h")
LOCALES=("ru" "en")

# Build the per-template override args for bootRun.
ENGINE_ARGS=()
for template in "${PILOTS[@]}"; do
  ENGINE_ARGS+=("--app.email.engine-by-template.$template=react_email")
done

cat <<EOF
================================================================
 Phase 1.5 GATE preview helper — ADR 0012
================================================================

Starting Qleex backend with REACT_EMAIL forced for the 3 pilots.
Press Ctrl-C to stop the backend.

When the boot completes ("Started Application in N seconds"),
open these URLs in your browser of choice. Compare each against
the corresponding MJML preview (open in a second window with
engine=mjml or just hit the same URL on a non-overridden build).

Preview URLs (3 templates × 2 locales = 6 cells):

EOF

for template in "${PILOTS[@]}"; do
  for locale in "${LOCALES[@]}"; do
    printf "  %-22s %s  →  http://localhost:8080/api/v1/admin/email-preview/%s?locale=%s&role=client\n" \
      "$template" "$locale" "$template" "$locale"
  done
done

cat <<EOF

For Outlook 2019 / Yandex Mail / Mail.ru / Gmail / iOS Mail
cross-client checks, save the rendered HTML to a file and send it
to a real inbox per the GATE runbook:

  docs/runbooks/email-rx-phase1-gate.md

================================================================

EOF

# Engine flag is set globally to mjml; per-template overrides handle the 3
# pilots. Authentication: the preview endpoint requires STAFF auth, so
# either log in via the admin UI first OR use the dev profile's preset
# staff token (see docs/test-accounts).
exec ./gradlew bootRun --args="\
--spring.profiles.active=local \
${ENGINE_ARGS[*]}"
