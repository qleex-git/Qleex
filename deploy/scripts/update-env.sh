#!/usr/bin/env bash
set -euo pipefail
# Usage: update-env.sh <env-file> <KEY> <VALUE>
ENV_FILE="$1"; KEY="$2"; VALUE="$3"
[[ -f "$ENV_FILE" ]] || { echo "File not found: $ENV_FILE" >&2; exit 1; }
SAFE_VALUE="${VALUE//&/\\&}"
if grep -qE "^${KEY}=" "$ENV_FILE"; then
  sed -i "s#^${KEY}=.*#${KEY}=${SAFE_VALUE}#" "$ENV_FILE"
else
  echo "${KEY}=${VALUE}" >> "$ENV_FILE"
fi
