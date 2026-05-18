# Runbook — Bumping `@qleex/email-components`

This runbook covers the coordinated procedure for updating the shared
`@qleex/email-components` package (the brand-token + Thymeleaf-bridge +
react-email component library extracted in Phase 5 of the email migration —
see `docs/adr/0012-react-email-migration.md`).

The package is consumed by:
- `qleex-git/Qleex` (backend) — all 34 react-email template files.
- `qleex-git/qleex-web` (frontend) — `src/app/global-error.tsx` initially;
  grows over time as more brand surfaces migrate to shared tokens.

## When to bump

| Change | Bump |
|---|---|
| Add a new brand token (e.g. `surfaceAccentDarkCancel`) | minor (`v0.1.0 → v0.2.0`) |
| Rename / remove a brand token | major (`v0.x.y → v1.0.0`) |
| Bug fix in a component (Outlook MSO tweak, sentinel regex hardening) | patch (`v0.1.0 → v0.1.1`) |
| Bump react-email/components peer range | minor + coordinated consumer bump |

**Until cutover** (Phase 3 of the migration): treat every change as **major
risk** even if semver-minor. Components are still under empirical validation
in Phase 1.5 GATE.

## Coordinated-bump checklist

When a token or component change lands, you MUST land it in three places in
this order. Don't skip — the SHA-pin chain is the safety net.

### Step 1 — Land + push the change in `qleex-git/email-components`

```bash
cd ~/Documents/projects/email-components

# Edit src/tokens.ts or src/components/<X>.tsx
# Run smoke tests
npm test                  # node --test → expect 4/4

# Rebuild dist/
npm run build

# Stage source + rebuilt dist together (always commit both)
git add src/ dist/ package.json

# Bump package.json `version` field manually (semver)
# (no Release Please here — see ADR 0012 §Phase 5 distribution decision)

git commit -m "feat: <description>"
git push origin master

# Tag the new version (optional but recommended for human-readable history)
git tag -a v0.X.Y -m "Release notes one-liner"
git push origin v0.X.Y

# Capture the SHA — you'll pin both consumers to it
NEW_SHA=$(git rev-parse HEAD)
echo "Pin to: $NEW_SHA"
```

### Step 2 — Bump the pin in `qleex-git/Qleex`

```bash
cd ~/Documents/projects/Qleex

# Edit package.json — update the SHA-pin to NEW_SHA
sed -i '' "s|email-components.git#[a-f0-9]\{40\}|email-components.git#$NEW_SHA|" package.json

# Refresh package-lock.json
npm install

# Verify compile is byte-identical (NO token rename = NO output change)
./gradlew compileEmailTemplates --rerun-tasks
git diff --stat src/main/resources/templates/email-rx/
# If non-empty: review the change is intentional, then commit.
# If empty: source-only refactor (most common case for token additions).

# Run full suite to be sure
./gradlew test ktlintMainSourceSetCheck

# Commit + push
git add package.json package-lock.json [+ any compiled HTML if it changed]
git commit -m "fix(email-migration): bump @qleex/email-components SHA-pin to <short-sha>"
git push origin <branch>
```

### Step 3 — Bump the pin in `qleex-git/qleex-web`

```bash
cd ~/Documents/projects/qleex-web

sed -i '' "s|email-components.git#[a-f0-9]\{40\}|email-components.git#$NEW_SHA|" package.json

npm install

# Verify suite
npm run lint
npx tsc --noEmit
npx vitest run
npm run build

git add package.json package-lock.json
git commit -m "chore(brand): bump @qleex/email-components SHA-pin to <short-sha>"
git push origin <branch>
```

**Always update both consumers in the same calendar day.** A SHA drift across
the two repos means the email-rendering brand surface and the web-UI brand
surface diverge — exactly what Phase 5 was built to prevent.

## CI authentication (one-time setup)

The `qleex-git/email-components` repo is **private**. CI runners in Qleex
and qleex-web need a token to clone it via git+https. Setup is one-time per
repo + once-per-year token rotation.

### Create the PAT (one-time)

1. Open <https://github.com/settings/personal-access-tokens/new> while
   signed in as the account that owns access to `qleex-git/email-components`.
2. **Token name**: `qleex-email-components-readonly-YYYY`.
3. **Resource owner**: `qleex-git`.
4. **Repository access**: "Only select repositories" → pick
   `qleex-git/email-components` only.
5. **Permissions** → **Repository permissions** → **Contents**: **Read-only**.
   No other permissions; leave Metadata at default (read-only is auto).
6. **Expiration**: 1 year. Set a calendar reminder to rotate it.
7. Click "Generate token". Copy the value.

### Add it as a secret in BOTH consumer repos

For each of:
- `qleex-git/Qleex` → Settings → Secrets and variables → Actions →
  New repository secret
- `qleex-git/qleex-web` → same path

Add a secret with:
- Name: `EMAIL_COMPONENTS_TOKEN`
- Value: the PAT from above.

### Rotation procedure (yearly)

1. ~30 days before expiry, repeat the "Create the PAT" step with a fresh
   token name (e.g. `qleex-email-components-readonly-2027`).
2. Update the `EMAIL_COMPONENTS_TOKEN` secret value in BOTH consumer repos.
3. Trigger a CI run on each repo to verify the new token works
   (`workflow_dispatch` on backend-ci.yml + frontend-ci.yml).
4. Once green, delete the old PAT at
   <https://github.com/settings/personal-access-tokens>.

## Local development setup

Local clones (Mac / Linux) need access to the private repo too. Two paths:

### Path A — gh CLI credential helper (recommended)

If `gh auth status` shows you're logged in, npm's git invocations inherit
the credentials transparently. No additional setup.

If `gh` is not installed: `brew install gh && gh auth login`.

### Path B — SSH key (if gh CLI is not available)

```bash
# Add your SSH key to GitHub if you haven't already:
# https://github.com/settings/keys

# Then in qleex-git/Qleex (and qleex-git/qleex-web) package.json, use the
# SSH form INSTEAD of git+https:
#   "@qleex/email-components": "git+ssh://git@github.com/qleex-git/email-components.git#<sha>"
#
# But CI uses git+https with the PAT, so keep the canonical form `git+https://`
# in package.json and use this local override only if needed:
#   git config --global url."git@github.com:qleex-git/".insteadOf "https://github.com/qleex-git/"
```

## Troubleshooting

### `npm install` fails with HTTP 404 on email-components

- **Local**: check `gh auth status` shows logged in. Run `gh auth refresh`
  if the token has expired.
- **CI**: check the `EMAIL_COMPONENTS_TOKEN` secret exists in the repo
  Settings → Secrets and variables → Actions. Verify the PAT hasn't expired
  at <https://github.com/settings/personal-access-tokens>.

### `npm install` fails with `Permission denied (publickey)`

- npm fell back to SSH because the package.json entry uses the `github:`
  shorthand (which defaults to SSH). The canonical form is
  `git+https://github.com/qleex-git/email-components.git#<sha>` — explicit
  HTTPS. Fix the package.json entry and re-install.

### `EmailHeadDarkModeTest` starts failing after a bump

The 7 brand classes (`qleex-bg`, `qleex-card`, `qleex-text`, etc.) must each
appear in BOTH the dark-mode @media block (as a selector) AND on at least
one element (as a class attribute) in every compiled template. If a token
rename causes a class hook to vanish, the test fails. Two fixes:
- Keep the old class name in `HeadMeta.tsx` as an alias for the new one.
- Update the test to use the new name.

### Compiled HTML diff is non-empty after a token-only bump

Expected ONLY when:
- The token's hex value changed (any consumer template using the token sees
  the new hex in its inline style).
- A component's structural output changed (Button HTML, Layout chrome, etc.).

If the change is NEITHER, investigate — likely a build-tool determinism
regression (TSX version, react-email version, juice version).

## Maintenance — keeping the composite action in sync

The composite action `setup-email-components-auth/action.yml` is
duplicated VERBATIM in two repos:

- `qleex-git/Qleex/.github/actions/setup-email-components-auth/action.yml`
- `qleex-git/qleex-web/.github/actions/setup-email-components-auth/action.yml`

GitHub Actions composite actions cannot be shared cross-repo unless the
source repo is public, which the user explicitly chose to avoid in
Phase 5. So both copies must be edited together. **A silent drift means
a security fix landed in one consumer but not the other.**

Sync procedure on every edit:

```bash
# 1. Edit either file
$EDITOR ~/Documents/projects/Qleex/.github/actions/setup-email-components-auth/action.yml

# 2. Copy to the other repo
cp ~/Documents/projects/Qleex/.github/actions/setup-email-components-auth/action.yml \
   ~/Documents/projects/qleex-web/.github/actions/setup-email-components-auth/action.yml

# 3. Verify byte-identical (no silent diff)
diff ~/Documents/projects/Qleex/.github/actions/setup-email-components-auth/action.yml \
     ~/Documents/projects/qleex-web/.github/actions/setup-email-components-auth/action.yml && \
  echo "✅ byte-identical"

# 4. Commit + push BOTH repos in the SAME calendar day
cd ~/Documents/projects/Qleex && git add .github/actions/setup-email-components-auth && \
  git commit -m "ci(security): <reason>" && git push origin master
cd ~/Documents/projects/qleex-web && git add .github/actions/setup-email-components-auth && \
  git commit -m "ci(security): <reason>" && git push origin master
```

The SHA256 of both files should match — quick check before each push:

```bash
shasum -a 256 \
  ~/Documents/projects/Qleex/.github/actions/setup-email-components-auth/action.yml \
  ~/Documents/projects/qleex-web/.github/actions/setup-email-components-auth/action.yml
# Two identical hashes expected.
```

Future improvement (not yet implemented): a CI cron job in the private
`email-components` repo that fetches both consumer files via the
`EMAIL_COMPONENTS_TOKEN` PAT (widened to also cover Qleex + qleex-web
metadata, OR a separate sync-check PAT) and compares the SHA256
nightly, posting a GitHub Issue on drift. Out of scope for Phase 5 ship.

## Future: vendored fallback (Phase 5b)

Plan §Phase 5 calls for a vendored fallback at `vendor/email-components/`
in each consumer repo, SHA-pinned to a known-good version for emergency
builds when GitHub is unreachable. Not yet implemented — defer until after
prod cutover stable. Track in `MEMORY.md` under TODO if needed sooner.

## Related docs

- `docs/adr/0012-react-email-migration.md` — origin of the extraction
- `docs/plans/react-email-migration.md` — full plan + Phase 5 acceptance
- `~/.claude/rules/common/email-templating.md` — invariants the package
  must preserve (8 compliance headers, no `th:utext`, fiscal structure)
