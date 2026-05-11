#!/usr/bin/env bash
# T21 — substitute {{placeholder}} tokens in legal templates from an env file.
#
# Usage:
#   scripts/legal-substitute.sh <env_file> [out_dir]
#
# Defaults:
#   env_file  — docs/legal/operator-info.env
#   out_dir   — dist/legal
#
# Reads `docs/legal/*.md` + `docs/legal/internal/*.md`, replaces every
# {{key}} from the env file, writes filled copies to <out_dir>/ mirroring
# the source tree. Fails if any required placeholder is unset OR if any
# {{...}} survives substitution (means the env file forgot a key).
#
# Skipped by design: README.md, PLACEHOLDERS.md, operator-info.env.example
# (these are operator-facing docs, not templates that go to lawyer).
#
# Cross-platform: pure bash + sed. Works in Git Bash on Windows.
# See docs/legal/PLACEHOLDERS.md for the canonical glossary.
set -euo pipefail

ENV_FILE="${1:-docs/legal/operator-info.env}"
OUT_DIR="${2:-dist/legal}"

if [[ ! -f "$ENV_FILE" ]]; then
    echo "FAIL: env file not found: $ENV_FILE" >&2
    echo "Create one from docs/legal/operator-info.env.example:" >&2
    echo "  cp docs/legal/operator-info.env.example docs/legal/operator-info.env" >&2
    exit 1
fi

# ── Load env file ──────────────────────────────────────────────────────
# We don't `source` the file — values may contain shell-special chars
# (spaces, «», etc.). Parse line-by-line into an associative array.
declare -A VARS
while IFS= read -r line || [[ -n "$line" ]]; do
    # Skip blanks and comments
    [[ -z "$line" || "$line" =~ ^[[:space:]]*# ]] && continue
    # Split KEY=VALUE on the FIRST =. Trailing whitespace stripped.
    if [[ "$line" =~ ^([a-zA-Z_][a-zA-Z0-9_]*)=(.*)$ ]]; then
        key="${BASH_REMATCH[1]}"
        value="${BASH_REMATCH[2]}"
        # Trim trailing whitespace/CR (Windows line endings)
        value="${value%$'\r'}"
        VARS["$key"]="$value"
    fi
done < "$ENV_FILE"

echo "Loaded ${#VARS[@]} placeholder values from $ENV_FILE"

# ── Validation ─────────────────────────────────────────────────────────
fail=0
fail_reason() { echo "FAIL: $1" >&2; fail=1; }

# ИНН: 10 digits (ООО) or 12 digits (ИП)
inn="${VARS[operator_inn]:-}"
if [[ -n "$inn" && ! "$inn" =~ ^[0-9]{10}$ && ! "$inn" =~ ^[0-9]{12}$ ]]; then
    fail_reason "operator_inn=\"$inn\" — должен быть 10 (ООО) или 12 (ИП) цифр"
fi

# КПП: 9 digits (ООО) or empty (ИП)
kpp="${VARS[operator_kpp]:-}"
if [[ -n "$kpp" && ! "$kpp" =~ ^[0-9]{9}$ ]]; then
    fail_reason "operator_kpp=\"$kpp\" — должен быть 9 цифр или пустым (для ИП)"
fi

# ОГРН: 13 (ОГРН) or 15 (ОГРНИП) digits
ogrn="${VARS[operator_ogrn]:-}"
if [[ -n "$ogrn" && ! "$ogrn" =~ ^[0-9]{13}$ && ! "$ogrn" =~ ^[0-9]{15}$ ]]; then
    fail_reason "operator_ogrn=\"$ogrn\" — должен быть 13 (ОГРН) или 15 (ОГРНИП) цифр"
fi

# email: basic shape check
email="${VARS[operator_email]:-}"
if [[ -n "$email" && ! "$email" =~ .+@.+\..+ ]]; then
    fail_reason "operator_email=\"$email\" — не похож на email"
fi

# date_of_signing: ISO YYYY-MM-DD
dos="${VARS[date_of_signing]:-}"
if [[ -n "$dos" && ! "$dos" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]; then
    fail_reason "date_of_signing=\"$dos\" — должен быть в формате YYYY-MM-DD"
fi

[[ $fail -eq 1 ]] && exit 1

# ── Substitute ─────────────────────────────────────────────────────────
mkdir -p "$OUT_DIR"
processed=0
unresolved_files=()

# Iterate the templates that contain placeholders (per `grep -rl '{{'`).
# Exclude operator-facing docs that also contain example `{{...}}` tokens:
#   - PLACEHOLDERS.md (the glossary itself)
#   - README.md (workflow doc, no placeholders today but defensive)
#   - operator-info.env.example (template for the env file)
mapfile -t TEMPLATES < <(
    grep -rl -E '\{\{[a-zA-Z_]+\}\}' docs/legal/ 2>/dev/null \
        | grep -v -E '(PLACEHOLDERS\.md|^docs/legal/README\.md$|operator-info\.env\.example)$' \
        || true
)

# Placeholders that are LEGITIMATELY filled per-incident (not pre-launch),
# so leaving them as `{{...}}` in the rendered output is correct — the
# operator fills them in the breach-runbook copy when an actual incident
# starts. See docs/legal/PLACEHOLDERS.md §6.
ALLOWED_SURVIVORS=(incident_id incident_title)

if [[ ${#TEMPLATES[@]} -eq 0 ]]; then
    echo "FAIL: no templates with {{placeholders}} found under docs/legal/" >&2
    exit 1
fi

for src in "${TEMPLATES[@]}"; do
    rel="${src#docs/legal/}"
    dst="$OUT_DIR/$rel"
    mkdir -p "$(dirname "$dst")"

    # Build a sed script: one s/{{key}}/value/g per known placeholder.
    # Pipe through sed once for performance + atomic write.
    sed_script=""
    for key in "${!VARS[@]}"; do
        value="${VARS[$key]}"
        # Escape sed metacharacters in the REPLACEMENT side:
        # backslash, ampersand, and the delimiter (we use |).
        esc_value="${value//\\/\\\\}"
        esc_value="${esc_value//|/\\|}"
        esc_value="${esc_value//&/\\&}"
        sed_script+="s|{{$key}}|$esc_value|g;"
    done

    sed "$sed_script" "$src" > "$dst"

    # Check for surviving placeholders in this file. Filter out
    # ALLOWED_SURVIVORS (incident-time tokens — see header doc).
    surviving=$(grep -oE '\{\{[a-zA-Z_]+\}\}' "$dst" 2>/dev/null | sort -u || true)
    if [[ -n "$surviving" ]]; then
        # Strip allowed survivors line-by-line.
        filtered=""
        while IFS= read -r token; do
            key="${token#\{\{}"; key="${key%\}\}}"
            allowed=0
            for a in "${ALLOWED_SURVIVORS[@]}"; do
                [[ "$key" == "$a" ]] && allowed=1 && break
            done
            [[ $allowed -eq 0 ]] && filtered+="$token "
        done <<< "$surviving"
        if [[ -n "$filtered" ]]; then
            unresolved_files+=("$dst: ${filtered%% }")
        fi
    fi

    processed=$((processed + 1))
done

echo "Rendered $processed templates → $OUT_DIR/"

if [[ ${#unresolved_files[@]} -gt 0 ]]; then
    echo "" >&2
    echo "FAIL: ${#unresolved_files[@]} file(s) have unresolved placeholders:" >&2
    printf '  %s\n' "${unresolved_files[@]}" >&2
    echo "" >&2
    echo "Add missing keys to $ENV_FILE and re-run." >&2
    echo "See docs/legal/PLACEHOLDERS.md for the full glossary." >&2
    exit 1
fi

echo "OK — all placeholders resolved. Templates ready for legal review:"
echo "  $OUT_DIR/"
