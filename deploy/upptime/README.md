# Upptime templates for `qleex-status`

These files are NOT used by the main Qleex repo. They're a starter kit
for creating the companion `qleex-status` GitHub repository which
hosts our public status page (https://status.qleex.com).

## Why a separate repo?

The status page MUST stay up when prod is down. Hosting it inside
this repo's `docs/` tree would couple them — a Yandex Cloud or our-VM
outage would also kill the status page. GitHub Pages on a separate
repo gives external infrastructure independence (Microsoft Azure
underneath), exactly what the status page needs.

## Files

| File | Destination in `qleex-status` |
|---|---|
| `.upptimerc.yml.template` | `.upptimerc.yml` (repo root) |
| `ISSUE_TEMPLATE/incident.yml` | `.github/ISSUE_TEMPLATE/incident.yml` |
| `ISSUE_TEMPLATE/maintenance.yml` | `.github/ISSUE_TEMPLATE/maintenance.yml` |
| `workflows/synthetic.yml.template` | `.github/workflows/synthetic.yml` |

## Bootstrap (one-time, runbook for first-launch)

```bash
# 1. Create the status repo from the Upptime template
gh repo create qleex-git/qleex-status --public --template=upptime/upptime

# 2. Clone locally + apply our templates
git clone https://github.com/qleex-git/qleex-status.git
cd qleex-status

cp ../Qleex/deploy/upptime/.upptimerc.yml.template .upptimerc.yml
mkdir -p .github/ISSUE_TEMPLATE .github/workflows
cp ../Qleex/deploy/upptime/ISSUE_TEMPLATE/incident.yml .github/ISSUE_TEMPLATE/
cp ../Qleex/deploy/upptime/ISSUE_TEMPLATE/maintenance.yml .github/ISSUE_TEMPLATE/
cp ../Qleex/deploy/upptime/workflows/synthetic.yml.template .github/workflows/synthetic.yml

git add . && git commit -m "feat(status): bootstrap upptime config"
git push origin main

# 3. Configure repo secrets (Settings → Secrets and variables → Actions)
gh secret set GH_PAT --body "$YOUR_PAT_WITH_REPO_SCOPE"

# 4. Enable GitHub Pages
gh api repos/qleex-git/qleex-status/pages -f source.branch=main -f source.path=/

# 5. Configure DNS — at the registrar / Yandex Cloud DNS:
#      status.qleex.com  CNAME  qleex-git.github.io.
#    Wait 5-10 min for propagation; verify with:
#      dig +short status.qleex.com

# 6. UptimeRobot setup (separate, parallel):
#    - https://uptimerobot.com → Pro plan ($10/mo for 1-min checks)
#    - Add monitors for the same URLs as in .upptimerc.yml
#    - Notification: Telegram bot (separate from QleexBot/QleexProBot)
#      using TG_SYNTHETIC_BOT_TOKEN secret + TG_CRITICAL_CHAT_ID.
```

## Maintenance

- Review the `.upptimerc.yml` once per quarter — add/remove sites as
  the host inventory shifts.
- File incidents via the `incident.yml` template; users see the body
  on the status page within 5 minutes of opening the issue.
- File scheduled maintenance via `maintenance.yml` ≥24h ahead.
- Postmortems go in the MAIN repo (`docs/postmortems/`) — link from
  the resolved status-page incident.

## See also

- Internal: `docs/status-page.md` — full setup walkthrough
- Internal: `docs/runbooks/README.md` — severity matrix
- External: https://upptime.js.org/docs/configuration
- External: https://uptimerobot.com/api
