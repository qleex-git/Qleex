# Go-live — remaining steps (new prod, 2026-06)

Concrete, current-state instructions to finish bringing Qleex live on the **new
single-machine prod**. Everything code/infra-side is already done (see
"Starting point"); what's left is DNS + live ops on the VM. All ops run from the
**Mac**.

## Starting point (already DONE — do NOT redo)
- Cloud `b1gg706f6ck65mtu2bnt` / folder `qleex-prod` `b1gfer0r8167qa9egct7`.
- `tofu apply` complete: VM **`51.250.78.159`** (instance `qleex-prod-vm`
  `fhmeq59kq9anflmmqdba`; an earlier draft of this doc said `111.88.244.183` — a
  stale IP from before a VM re-create, corrected 2026-06-08), VPC, 2 buckets,
  Lockbox×2, Postbox, Container Registry `crp9jtd58o773bfq2no4`, 6 service accounts.
- Images built, **Trivy-clean + cosign-signed**, in CR:
  - `cr.yandex/crp9jtd58o773bfq2no4/qleex-backend:e566a08ac797e87a47ec2676d63229638ac6176b`
  - `cr.yandex/crp9jtd58o773bfq2no4/qleex-frontend:5d5554338468ec2d0628e573c77f6f6bbd685744`
- Lockbox `qleex-prod-app-env` populated (61 keys, incl. the image refs above).
- GitHub deploy secrets set in both repos. `yc` profile points at the new cloud+folder.
- Mac prereqs: `~/.ssh/qleex_prod` keypair ✓, `awscli` 2.34.60 ✓.

---

## Step A — Cloudflare API token
1. https://dash.cloudflare.com/profile/api-tokens → **Create Token** → template
   **"Edit zone DNS"**, scoped to zone **qleex.com** (perms: `Zone:DNS:Edit` +
   `Zone:Zone:Read`).
2. Save the token value to the repo (gitignored):
   ```bash
   mkdir -p ~/Documents/projects/Qleex/.secrets/prod && chmod 700 ~/Documents/projects/Qleex/.secrets/prod
   printf '%s' '<TOKEN>' > ~/Documents/projects/Qleex/.secrets/prod/cloudflare-api.token
   chmod 600 ~/Documents/projects/Qleex/.secrets/prod/cloudflare-api.token
   ```
   > Do NOT paste the token back into chat. The publish-dns script reads it from this file.

---

## Step B — DNS A records → VM (`51.250.78.159`)
Create **A records** pointing at the VM. Two zones:

**Zone `qleex.com`** (Cloudflare) — 7 records, proxy **OFF (DNS-only / grey cloud)**
so Let's Encrypt HTTP-01 + the backend see real client IPs:

| Name | Type | Value |
|---|---|---|
| `@` (qleex.com) | A | 51.250.78.159 |
| `www` | A | 51.250.78.159 |
| `api` | A | 51.250.78.159 |
| `mta-sts` | A | 51.250.78.159 |
| `master` | A | 51.250.78.159 |
| `admin` | A | 51.250.78.159 |
| `support` | A | 51.250.78.159 |

**Zone `qleex.ru`** (wherever qleex.ru's nameservers are — registrar or Cloudflare) — 2 records:

| Name | Type | Value |
|---|---|---|
| `@` (qleex.ru) | A | 51.250.78.159 |
| `www` | A | 51.250.78.159 |

> qleex.ru just 301-redirects to qleex.com (nginx block already present), but it
> still needs A records + its own TLS cert so the redirect serves over HTTPS.

Verify propagation before proceeding:
```bash
for h in qleex.com www.qleex.com api.qleex.com mta-sts.qleex.com master.qleex.com admin.qleex.com support.qleex.com qleex.ru www.qleex.ru; do
  echo "$h -> $(dig +short "$h" A | tail -1)"   # expect 51.250.78.159
done
```

---

## Step C — Bootstrap the stack (on the VM)

**C0 — stage the read-only deploy key (one-time; resolves the private-repo clone).**
The repo is private and `bootstrap-vm.sh` now clones over SSH using a read-only
deploy key. Org-level deploy keys were enabled 2026-06-08 and the public key
`qleex-prod-vm-readonly-2026` (id 153790730) is on `qleex-git/Qleex`. Copy the
matching **private** key (on the ops Mac at `~/.ssh/qleex_repo_deploy`) to the VM
BEFORE running bootstrap:
```bash
scp -i ~/.ssh/qleex_prod ~/.ssh/qleex_repo_deploy ubuntu@<vm-ip>:~/.ssh/qleex_repo_deploy
ssh -i ~/.ssh/qleex_prod ubuntu@<vm-ip> 'chmod 600 ~/.ssh/qleex_repo_deploy'
```
> bootstrap defaults `QLEEX_REPO=git@github.com:qleex-git/Qleex.git` and reads the
> key from `$QLEEX_DEPLOY_KEY` (default `/home/ubuntu/.ssh/qleex_repo_deploy`); it
> pins github.com's host key automatically. It fails fast with a clear message if
> the key is missing.

```bash
ssh -i ~/.ssh/qleex_prod ubuntu@<vm-ip>
sudo bash /opt/qleex/deploy/scripts/bootstrap-vm.sh   # first run SSH-clones the repo to /opt/qleex
```
What it does: installs Docker, clones `/opt/qleex` (SSH + deploy key), renders
`.env.prod` from Lockbox (`fetch-secrets.sh`, metadata-auth via the attached VM
SA), pulls the images from CR, `docker compose up`, waits for `/actuator/health = UP`.
> Postgres + Redis come up as containers; Flyway applies the **squashed
> `V1__baseline`** automatically on first backend start (container superuser →
> `CREATE EXTENSION` works). New migrations continue at V2+.

---

## Step D — TLS certs (on the VM)
Issue certs for **both zones** in one run (passing `--domain` replaces the
default set, so list ALL of them — incl. mta-sts + qleex.ru):
```bash
sudo bash /opt/qleex/deploy/scripts/cert-bootstrap.sh \
  --email ops@qleex.com \
  --domain qleex.com --domain www.qleex.com --domain api.qleex.com \
  --domain mta-sts.qleex.com \
  --domain master.qleex.com --domain admin.qleex.com --domain support.qleex.com \
  --domain qleex.ru --domain www.qleex.ru
```
Produces two certs — `live/qleex.com/` (7 SANs) + `live/qleex.ru/` (2 SANs) —
which is exactly what `qleex.conf.hardened` references, then switches nginx to
the hardened config and reloads.
> If qleex.ru DNS isn't ready yet, certbot for the qleex.ru group fails and the
> script exits — get qleex.ru A records live first (Step B), or temporarily drop
> the two `--domain qleex.ru*` flags (the hardened conf's qleex.ru block then
> needs its cert before the next nginx reload).

---

## Step E — Email engine (Postbox) — BLOCKING for magic-link / OTP
1. Configure an aws profile for Postbox (SES v2 over the YC endpoint), using the
   `POSTBOX_ACCESS_KEY`/`POSTBOX_SECRET_KEY` (in Lockbox `qleex-prod-postbox` /
   `tofu output`):
   ```bash
   aws configure --profile qleex-postbox      # access key + secret; region ru-central1
   ```
2. Provision the Postbox identity + config sets (writes DKIM tokens to
   `.secrets/prod/postbox-identity.json`):
   ```bash
   bash deploy/scripts/provision-postbox.sh prod qleex.com
   ```
3. Publish email DNS (DKIM CNAMEs + SPF + DMARC + MTA-STS + TLS-RPT) to Cloudflare:
   ```bash
   bash deploy/scripts/publish-dns-cloudflare.sh        # reads .secrets/prod/cloudflare-api.token + postbox-identity.json
   ```
4. **Gate** — must be green before accepting real mail:
   ```bash
   bash deploy/scripts/check-email-dns.sh qleex.com
   ```
   It requires DMARC `p=quarantine` or `p=reject`. The script publishes `p=none`
   first; once `dmarc-reports@qleex.com` is clean, tighten to `p=quarantine`
   (edit the `_dmarc` TXT in `publish-dns-cloudflare.sh`, re-run it).

---

## Step F — First admin
```bash
ssh -i ~/.ssh/qleex_prod ubuntu@51.250.78.159
bash /opt/qleex/deploy/scripts/seed-admin.sh <phone> "<Name>"
```

## Step G — Verify
```bash
bash /opt/qleex/deploy/scripts/smoke-test.sh
curl -s https://qleex.com/api/v1/public/config         # NOT a Cloudflare 530
curl -sI https://api.qleex.com/api/v1/public/config     # api host reaches backend
curl -sI https://qleex.ru                               # 301 → https://qleex.com
```
> smoke-test is also where the Telegram bot tokens + SMSC OTP send get
> exercised live (couldn't validate locally — no egress).

## Step H — Backups + feature flags (last)
```bash
sudo bash /opt/qleex/deploy/scripts/install-backup-cold.sh    # cron + GPG → cold-backup bucket
```
Magic-link is already `MAGIC_LINK_ENABLED=true` in Lockbox. To kill-switch per
env: `update-env.sh .env.prod MAGIC_LINK_ENABLED false && docker compose ... up -d --force-recreate backend`.

---

## Step I — staff-auth (Phases 1–4a) prerequisites

The staff-auth hardening (passkeys, step-up, dual-control, time-bound roles, breached-password,
risk-based login) is all merged. Most of it is dormant behind flags, but **one prerequisite is a hard
boot gate** because the prod profile is `prod`:

🔴 **`WEBAUTHN_RP_ID` + `WEBAUTHN_ORIGINS` MUST be in Lockbox `qleex-prod-app-env` before deploying the
staff-auth backend image.** `WebAuthnStartupValidator` (`@Profile prod,staging`) **refuses to boot** if
`rp-id` is still `localhost` or origins aren't https. Add:
```
WEBAUTHN_RP_ID=qleex.com
WEBAUTHN_ORIGINS=https://admin.qleex.com,https://support.qleex.com
```
> `rp-id` is **immutable** — changing it later invalidates every enrolled passkey. Set it once, correctly.
> (The currently-deployed image predates staff-auth and has no such validator; this gate applies the
> moment you build+deploy an image containing V77–V81 / the WebAuthn code.)

All other staff-auth flags have safe defaults (off) and need NO Lockbox key to boot — add them only
when you enable each feature, per `docs/runbooks/staff-auth.md` (Feature flags + Go-live sequence):
`STAFF_DUAL_CONTROL_REQUIRED`, `STAFF_BREACH_CHECK_ENABLED`, `STAFF_LOGIN_RISK_ALERTS_ENABLED`,
`STAFF_SECURITY_ALERT_EMAIL`, `STAFF_IP_ALLOWLIST`, `STAFF_IP_ALLOWLIST_ENFORCE`. Enable order +
preconditions (≥2 SUPER_ADMINs for dual-control, 100% enrollment for `mfa-required`, log-only→enforce
for the IP allowlist) are in that runbook.

The Phase-4b Prometheus alert rules (`deploy/monitoring/prometheus/rules/staff-auth.yml`) are already
committed and auto-load via the `rules/*.yml` glob — once Prometheus is up, confirm the metric names
against `/actuator/prometheus | grep staff` and tune thresholds.

> **VM IP caveat:** if the VM was stopped/restarted since this runbook was written, its public IP may
> differ from `51.250.78.159` — re-check (`yc compute instance get …`) and update the Step B DNS records.

## Minimum to "open" = Steps A–G. BLOCKING gates before real users:
- `check-email-dns.sh` green (else sign-in mail → spam).
- `smoke-test.sh` green.
- Cold-backup cron installed.
- DMARC tightened to `p=quarantine`+.

## Deferred (do before real traffic, intentionally postponed)
- Rotate the YC OAuth token + revoke the old GitHub PAT (see memory `prod-infra-2026-06-03`).
- Tighten `admin_ssh_cidrs` from `0.0.0.0/0` in tfvars.
- Fix `NEXT_PUBLIC_GA` GitHub secret (analytics; non-blocking).

## Post-launch (after soak)
- **Email engine:** prod renders via **react-email**, and **both retire phases are done** —
  Phase-4 MJML retire (commit c206b8ce, MJML toolchain deleted) AND Phase-4b engine-flag retire
  (`EmailEngineFlag`/`EmailEngineProperties`/`EmailEngineAuditEmitter`/`EmailMigrationStatusController`
  + `app.email.engine` config removed; `EmailTemplateRenderer` hardcodes `templates/email/`). No
  engine flag remains anywhere. The committed react-email HTML is byte-identical to a fresh
  `./gradlew compileEmailTemplates`; full suite + ktlint green. **ADR 0012 fully closed.** See
  `docs/runbooks/email-engine-cutover.md`.
