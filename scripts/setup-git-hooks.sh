#!/usr/bin/env sh
#
# One-shot dev setup: wire `.githooks/` as the git hooks directory for
# this clone. Idempotent — running twice is a no-op.
#
# Why per-clone setup instead of a checked-in hooks directory that "just
# works": git intentionally requires opt-in (`core.hooksPath`) so a
# malicious PR cannot ship a hook that runs on the reviewer's machine.
# Every fresh clone needs to opt in once.
#
# What this gives you:
#   commit-msg  — Conventional Commits format check
#   pre-commit  — ktlint on staged .kt files (skipped if no .kt staged)
#   pre-push    — refuse force-push / non-fast-forward to master
#                 (compensating control for I49-6 — branch protection
#                 requires GitHub Pro on private repos)
#
# Bypass for genuine emergency: `git commit --no-verify` /
# `git push --no-verify`. CI still gates.
#
# Usage:
#   bash scripts/setup-git-hooks.sh

set -e

REPO_ROOT=$(git rev-parse --show-toplevel)
HOOKS_DIR="$REPO_ROOT/.githooks"

if [ ! -d "$HOOKS_DIR" ]; then
    echo "ERROR: $HOOKS_DIR does not exist. Run from inside the Qleex repo." >&2
    exit 1
fi

# Make hooks executable. On Windows + msys/Git Bash the file mode is
# represented under NTFS as 644 by default; chmod is still the right
# command — git tracks the executable bit independently.
chmod +x "$HOOKS_DIR"/* 2>/dev/null || true

CURRENT=$(git config --get core.hooksPath || echo "")
TARGET=".githooks"

if [ "$CURRENT" = "$TARGET" ]; then
    echo "✓ core.hooksPath already set to $TARGET — nothing to do."
    exit 0
fi

git config core.hooksPath "$TARGET"

echo "✓ Wired $TARGET → core.hooksPath"
echo ""
echo "  Hooks active:"
echo "    .githooks/commit-msg  — Conventional Commits check"
echo "    .githooks/pre-commit  — ktlint on staged Kotlin files"
echo "    .githooks/pre-push    — refuse force-push to master"
echo ""
echo "  Bypass for emergency: git commit --no-verify / git push --no-verify"
