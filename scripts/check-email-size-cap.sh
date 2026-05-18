#!/usr/bin/env bash
# check-email-size-cap.sh
#
# Belt-and-suspenders guard on compiled email HTML size. The Node build
# script (scripts/build-email-templates.js:146 GMAIL_BUILD_WARN_BYTES)
# warns at 80 KB but doesn't fail. This script makes 80 KB a hard cap.
#
# Why 80 KB:
#  - Gmail clips message bodies at ~102 KB on the wire (post-MIME). 80 KB
#    HTML leaves room for plain-text body + headers + signature wrapping
#    without crossing the clip threshold.
#  - Crossing the clip turns a "click to view full message" into a footgun:
#    legal footer / unsubscribe link get clipped, breaking 152-ФЗ compliance
#    AND RFC 8058 one-click unsubscribe.
#
# Runs against BOTH templates/email/ (MJML output) and templates/email-rx/
# (react-email output, when Phase 1+ ships it). ADR 0012 invariant: react-
# email migration must not regress through this cap.

set -euo pipefail

readonly CAP_BYTES=$(( 80 * 1024 ))
EXIT=0

for dir in "src/main/resources/templates/email" "src/main/resources/templates/email-rx"; do
  if [ ! -d "$dir" ]; then
    continue
  fi
  while IFS= read -r file; do
    size=$(wc -c < "$file" | tr -d ' ')
    if [ "$size" -gt "$CAP_BYTES" ]; then
      size_kb=$(( size / 1024 ))
      echo "❌ $file is ${size_kb} KB (${size} bytes), exceeds 80 KB cap. Gmail clipping risk." >&2
      EXIT=1
    fi
  done < <(find "$dir" -maxdepth 1 -name "*.html" -type f)
done

if [ $EXIT -eq 0 ]; then
  echo "✅ All compiled email HTML files ≤ 80 KB."
fi

exit $EXIT
