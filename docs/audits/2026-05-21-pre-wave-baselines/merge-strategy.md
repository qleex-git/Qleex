# Merge strategy: mac-dev → master

Decision captured 2026-05-21 per plan v2.

## Decision: **merge-commit** (NOT squash, NOT rebase)

```bash
# When ready to graduate a wave from mac-dev → master:
git checkout master
git pull origin master
git merge --no-ff mac-dev -m "Merge wave X-Y from mac-dev (closes …)"
git push origin master
```

## Rationale

- Audit closure trail lives in per-wave commits на mac-dev (11 waves, ~15 sub-commits with V57 split + Wave 11 sub-commits).
- **Squash** loses individual `closes <ids>` per wave → next audit can't bisect to "which wave fixed B5".
- **Rebase** rewrites mac-dev hashes → audit doc closure references break (`[CLOSED in WAVE 1d (<sha>)]` points to nothing).
- **Merge-commit (`--no-ff`)** preserves both branch topology и individual commit history. Trail survives. Future `git log --first-parent master` shows clean wave sequence.

## Branch protection settings

GitHub repo `qleex-git/Qleex`:
- "Require pull request reviews" — OFF for `mac-dev → master` per `direct-push-authorized.md` (personal repo)
- "Require linear history" — must be OFF (we want merge commits)
- "Allow squash merging" — OK to leave on for OTHER PRs, but our manual merge uses `git merge --no-ff` explicitly

`qleex-git/qleex-web` — same.

## Cadence

Per wave (after 24h staging soak gate where applicable):
1. Verify CI green on mac-dev
2. Verify staging deploy successful + 24h synthetic traffic clean
3. `git merge --no-ff mac-dev -m "Merge Wave X from mac-dev"` on master
4. Push to remote
5. Annotate audit doc with `[CLOSED in WAVE X (<master-sha>)]` (use master merge SHA, not mac-dev sha — points to a stable history line)

## Tags

Per plan, release-please bumps version on conventional commits в master. Wave commits use `fix(audit):` / `feat(audit):` / `chore(audit):` prefixes — release-please picks up `fix` → patch, `feat` → minor.

Decision: **do NOT manually tag** between waves. Let release-please bump after final Wave 11 master merge → single combined release describing the audit-fix sweep.
