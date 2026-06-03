# Go-Live Runbook — minimal production bring-up (from Mac)

Stand up a fresh prod VM and take Qleex live. **All ops run from the Mac**
(consolidated 2026-06-03 — see CLAUDE.md). Code is launch-ready; CI green.

> The launch toolkit is `deploy/scripts/*` — this runbook is the order to run
> them in. Each script is idempotent and self-documents its flags in its header.
> Rollback: `docs/runbooks/deploy-rollback.md`. Feature flags: the per-feature
> toggle runbooks (e.g. `magic-link-toggle.md`).

## Track labels
A6 = Terraform VM, A7 = DNS, A9/A10 = bootstrap, A11 = TLS (referenced in the
script headers / infra-plan).

---

## Step 0 — one-time Mac setup (first run only)

```bash
/Users/kirill/yandex-cloud/bin/yc init          # authenticate yc (profile is empty by default)
brew install awscli                              # provision-postbox.sh uses `aws sesv2` (Postbox = SES v2)
ssh-keygen -t ed25519 -f ~/.ssh/qleex_prod -C qleex-prod   # SSH key for the VM
```

Also bring onto the Mac (were on the old Windows box): the **tofu config
(`.tf`)**, the **S3 backend credentials**, and **`prod.tfvars`**. Confirm
`tofu` works: `tofu version` → v1.12.0, `~/.config/opentofu/tofurc` has the
Yandex mirror.

Secrets: ensure Lockbox `qleex-prod-app-env` is current (`deploy/scripts/gen-secrets.sh`
to (re)generate; values include `JWT_SECRET`, DB creds, Postbox keys + webhook
secret, Cloudflare API token, Telegram tokens, `MAGIC_LINK_ENABLED`).

---

## Steps 1–8 — the launch

### 1. Provision the VM (Track A6)
```bash
tofu apply        # new VM + runtime SA (lockbox.payloadViewer on qleex-prod-app-env)
                  # + your ~/.ssh/qleex_prod.pub in VM metadata
```
Record the new external IP → `<NEW_IP>`.

### 2. DNS → new IP, via Cloudflare (Track A7)
`qleex.com` is delegated to Cloudflare. Point the apex + context subdomains at
`<NEW_IP>`:
```bash
bash deploy/scripts/publish-dns-cloudflare.sh    # email + host records (reads CF token from .secrets/prod/)
```
Ensure A records exist for: `qleex.com`, `master.qleex.com`, `admin.qleex.com`,
`support.qleex.com` (the old prod was missing the staff subdomains).

### 2.5. Managed-PostgreSQL extensions + DB/user — BLOCKING, do BEFORE bootstrap
Prod DB is **Yandex Managed PostgreSQL** (external — there is no postgres service in
`docker-compose.prod.yml`). Flyway runs automatically on backend startup
(`baseline-on-migrate=false` → applies the full chain / squashed baseline to a fresh,
empty DB; no manual `flyway migrate` step). **But V1/V25 do `CREATE EXTENSION
btree_gist, pg_trgm, postgis, pgcrypto`, which on Managed PG can only be enabled at
the CLUSTER level — the app user cannot create them.** If they aren't pre-enabled,
Flyway V1 fails and the backend won't start.

So, before Step 3, ensure on the managed cluster:
- the `qleex` database + app user exist (usually provisioned by `tofu apply`);
- the four extensions are enabled — verify your tofu has the `extension` blocks on the
  `yandex_mdb_postgresql_cluster`, OR enable via console / `yc managed-postgresql cluster
  update <id> --extensions btree_gist,pg_trgm,postgis,pgcrypto` (exact CLI per current yc).

If the DB was wiped / the cluster recreated, RE-enable the extensions before the first
backend boot. (After a squash, the fresh empty DB just gets the new baseline via Flyway
— nothing else to do, given the extensions are present.)

### 3. Bootstrap the stack (Track A9/A10)
```bash
ssh -i ~/.ssh/qleex_prod ubuntu@<NEW_IP>
sudo bash deploy/scripts/bootstrap-vm.sh
```
Installs Docker, clones `/opt/qleex`, renders `.env.prod` from Lockbox
(`fetch-secrets.sh`, metadata-auth as the attached SA), `docker compose up`,
waits for `/actuator/health` = UP.

### 4. TLS (Track A11) — on the VM
```bash
sudo bash deploy/scripts/cert-bootstrap.sh        # nginx + Let's Encrypt for qleex.com + subdomains
```

### 5. Email engine — BLOCKING for magic-link / OTP
```bash
bash deploy/scripts/provision-postbox.sh          # Postbox identity + config sets (UNTRACKED/TRACKED)
bash deploy/scripts/check-email-dns.sh            # GATE: DKIM x3 CNAMEs, SPF, DMARC, MTA-STS, TLS-RPT
```
> `check-email-dns.sh` requires DMARC `p=quarantine`/`p=reject` for cutover —
> tighten it from the current `p=none` before going live.

### 6. First admin
```bash
bash deploy/scripts/seed-admin.sh <phone> "<Name>"   # creates the first ADMIN via SQL (reads .env.prod)
```

### 7. Verify
```bash
bash deploy/scripts/smoke-test.sh                     # hits every launch-critical surface, fails fast
curl -s https://qleex.com/api/v1/public/config        # must respond (NOT Cloudflare 530)
```

### 8. Backups + feature flags
```bash
sudo bash deploy/scripts/install-backup-cold.sh       # cold-backup bucket + cron + GPG (on the VM)
# (optional) sudo bash deploy/scripts/install-sypexgeo.sh   # geo-by-IP
```
Enable features last, **magic-link last of all** — follow
`docs/runbooks/magic-link-toggle.md` (FE flag is already set; on the VM set
`MAGIC_LINK_ENABLED=true` in `.env.prod` and recreate the backend).

---

## Minimum to "open" = Steps 1–7
Steps 4 (TLS) and 5 (email) are non-negotiable — without them sign-in does not
work. Steps 8 follow immediately.

## BLOCKING gates before accepting real users
- `check-email-dns.sh` green (else mail → spam → users can't sign in).
- `smoke-test.sh` green.
- Cold-backup cron installed (Step 8) before real traffic.
- DMARC tightened to `p=quarantine` or stronger.

## Rollback
See `docs/runbooks/deploy-rollback.md`. Fast feature kill-switch (no rebuild):
flip `MAGIC_LINK_ENABLED=false` in `.env.prod` and recreate the backend.
