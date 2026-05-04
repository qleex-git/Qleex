# Yandex Cloud bootstrap (VM + PG + Redis + S3 + Lockbox + KMS)

**I-block**: I16 + I27-4 + I27-6 (combined — these are interdependent)
**Effort**: 2-3 hours for first-time bootstrap (mostly waiting for resources to spin up)
**Pre-requisites**: Yandex passport account, billing card attached, OpenTofu installed locally
**Cost**: ~5 000-12 000 ₽/month for split (managed PG + managed Redis + VM); see `infra-plan.md` I16-3 for tier sizing.

This checklist combines what would otherwise be 3+ separate ones because
Terraform composition (`infra/terraform/environments/prod`) creates them
together. The boundary lines are administrative, not operational.

## Pre-flight

- [ ] Yandex Cloud account at https://cloud.yandex.ru. Tied to the
      founder's email; 2FA enabled.
- [ ] Billing card added → Cloud → Billing. WITHOUT billing, you get
      a 30-day trial; managed services are not available on trial
      tier so you'll hit a wall quickly.
- [ ] `yc` CLI installed locally:
      ```bash
      curl -sSL https://storage.yandexcloud.net/yandexcloud-yc/install.sh | bash
      yc init   # interactive — links your laptop to your account
      ```
- [ ] `tofu` installed locally (https://opentofu.org/docs/intro/install/).
- [ ] `terraform.tfvars` file prepared OUTSIDE of git (rendered onto
      the operator's laptop) with the externally-issued secrets:
      `TELEGRAM_*_BOT_TOKEN`, `TBANK_PASSWORD`, `SMTP_PASSWORD` (the
      Yandex 360 one — see `yandex-mail-smtp.md`), `SENTRY_DSN` if
      already created. Auto-generated secrets (`JWT_SECRET`,
      `OTP_PEPPER`, etc.) are produced by `random_password` resources
      in modules — no manual entry.
- [ ] Decided VM tier — start at 2 vCPU / 4 GB / 30 GB SSD (split
      mode with managed PG + Redis). Scale up via tofu when load
      profile is known.

## Walkthrough

### Phase A — bootstrap state bucket + deployer SA (one-time, EVER)

These are the chicken-and-egg resources: Terraform state itself
needs a bucket, the bucket needs an IAM SA, the SA needs a folder.

1. Create the **prod folder** in YC console:
   - https://console.cloud.yandex.ru → "Add cloud folder"
   - Name: `qleex-prod`
   - Cloud: <your default cloud>
   - Description: "Production infrastructure"
   - Save the `folder_id` (looks like `b1g...`); paste into
     `infra/terraform/bootstrap/terraform.tfvars`.

2. **Bootstrap apply** (creates the state bucket + deployer SA +
   Lockbox to hold the SA's static keys):

   ```bash
   cd infra/terraform/bootstrap
   tofu init
   tofu plan
   tofu apply   # confirm with `yes`
   ```

3. **Copy the bootstrap deployer keys** into your local `~/.config/yc/`
   so subsequent `tofu apply` uses them:

   ```bash
   eval "$(yc lockbox payload get --name qleex-bootstrap-deployer --format json | \
     jq -r '.entries[] | "export \(.key)=\(.text_value)"')"
   ```

### Phase B — production environment composition

```bash
cd infra/terraform/environments/prod
tofu init -backend-config="access_key=$AWS_ACCESS_KEY_ID" \
          -backend-config="secret_key=$AWS_SECRET_ACCESS_KEY"
tofu plan
tofu apply   # ~15-20 min for managed PG to come up
```

This creates (per `environments/prod/`):
- VPC `qleex-prod-net` + subnet `qleex-prod-ru-central1-a`
- VM `qleex-prod-vm` (with cloud-init that pre-installs Docker)
- Managed Postgres `qleex-prod-pg`
- Managed Redis `qleex-prod-redis`
- Object Storage bucket `qleex-prod-media` + dedicated SA
- Object Storage bucket `qleex-prod-cold-backups` + dedicated SA
- Lockbox secret `qleex-prod-app-env` (holds all the auto-generated +
  manually-entered secrets)
- KMS key for Lockbox encryption
- DNS zone `qleex.com.` (only on the prod root, not staging)

### Phase C — bake secrets into Lockbox

After `tofu apply` completes, manually populate the externally-issued
secrets into Lockbox (the Terraform-managed entries are already there):

```bash
yc lockbox version add qleex-prod-app-env \
  --description "Manual: bot tokens, T-Bank, SMTP" \
  --payload '[
    {"key":"TELEGRAM_CLIENT_BOT_TOKEN","text_value":"<from BotFather>"},
    {"key":"TELEGRAM_MASTER_BOT_TOKEN","text_value":"<from BotFather>"},
    {"key":"TBANK_TERMINAL_KEY","text_value":"<from T-Bank>"},
    {"key":"TBANK_PASSWORD","text_value":"<from T-Bank>"},
    {"key":"SMTP_PASSWORD","text_value":"<Yandex 360 app password>"},
    {"key":"VAPID_PUBLIC_KEY","text_value":"<from gen-vapid.sh>"},
    {"key":"VAPID_PRIVATE_KEY","text_value":"<from gen-vapid.sh>"},
    {"key":"SENTRY_DSN","text_value":"<from sentry.io>"},
    ...
  ]'
```

Or render via the helper (see `gen-secrets.sh --env-file`) and import
the file into Lockbox via web UI.

### Phase D — VM bootstrap (cloud-init or post-SSH)

1. SSH to the VM:
   ```bash
   ssh ubuntu@$(cd infra/terraform/environments/prod && tofu output -raw vm_external_ip)
   ```
2. Install Docker if cloud-init didn't:
   ```bash
   curl -fsSL https://get.docker.com | sh
   sudo usermod -aG docker ubuntu
   exit && ssh ubuntu@<ip>   # re-login for group
   ```
3. Pull deploy artefacts:
   ```bash
   sudo mkdir -p /opt/qleex
   sudo chown ubuntu:ubuntu /opt/qleex
   git clone https://github.com/qleex-git/Qleex.git /opt/qleex
   ```
4. Fetch secrets onto VM:
   ```bash
   bash /opt/qleex/deploy/scripts/fetch-secrets.sh > /opt/qleex/.env.prod
   chmod 600 /opt/qleex/.env.prod
   ```
5. Bring up monitoring profile:
   ```bash
   cd /opt/qleex
   docker compose -f docker-compose.prod.yml --profile monitoring up -d
   bash deploy/scripts/wait-health.sh
   ```

### Phase E — Nginx + Let's Encrypt (post-DNS cutover)

See `dns-cutover.md` first — DNS must be pointed at the VM IP before
Let's Encrypt http-01 challenge can succeed.

```bash
sudo install -d /etc/nginx/qleex/snippets
sudo install -m 0644 /opt/qleex/deploy/nginx/snippets/*.conf /etc/nginx/qleex/snippets/
sudo install -m 0644 /opt/qleex/deploy/nginx/qleex.conf.hardened /etc/nginx/sites-available/qleex
sudo ln -sf /etc/nginx/sites-available/qleex /etc/nginx/sites-enabled/qleex
sudo rm -f /etc/nginx/sites-enabled/default

# Issue certs
sudo certbot --nginx -d qleex.com -d www.qleex.com -d api.qleex.com \
                       -d master.qleex.com -d admin.qleex.com \
                       -d mta-sts.qleex.com

sudo nginx -t
sudo systemctl reload nginx
```

## Map results to env vars

Lockbox secret `qleex-prod-app-env` becomes the source-of-truth for
all of `.env.prod`. Don't track which YC console field maps where —
Terraform handles that. The keys you'll find in the secret:

```
DATABASE_URL, DATABASE_USERNAME, DATABASE_PASSWORD
REDIS_HOST, REDIS_PORT, REDIS_PASSWORD
S3_ENDPOINT, S3_REGION, S3_ACCESS_KEY, S3_SECRET_KEY, S3_BUCKET, S3_PUBLIC_URL
COLD_BACKUP_S3_ENDPOINT, COLD_BACKUP_S3_BUCKET, COLD_BACKUP_S3_ACCESS_KEY, COLD_BACKUP_S3_SECRET_KEY
JWT_SECRET, OTP_PEPPER
+ all manually-injected (TELEGRAM_*, TBANK_*, SMTP_*, VAPID_*, SENTRY_DSN, ...)
```

## Verification

```bash
# 1. tofu state is consistent
tofu plan   # should report "No changes."

# 2. VM reachable
ping -c 3 $(tofu output -raw vm_external_ip)

# 3. Backend health (after Phase D + E)
curl -fsS https://api.qleex.com/actuator/health/liveness

# 4. Run smoke-test.sh
bash /opt/qleex/deploy/scripts/smoke-test.sh
```

## Common pitfalls

- **Bootstrap chicken-and-egg**: if you wipe `~/.config/yc` between
  bootstrap and main apply, the deployer keys are unreachable.
  Mitigation: always export them into the shell BEFORE running main
  apply (Phase A step 3 above).
- **Managed PG slow to provision** (8-15 min). Don't `Ctrl-C` `tofu apply`
  partway — recovery requires manual state inspection.
- **Lockbox secret-iam delay**: VM SA gets `lockbox.payloadViewer`
  via `yandex_lockbox_secret_iam_member`. There's a 30-90s
  propagation delay. If `fetch-secrets.sh` errors with 403 on first
  attempt, wait 1 min + retry.
- **Default folder ≠ prod folder**: easy to accidentally provision
  resources into `default` if `yc config get folder-id` wasn't
  updated. Verify with `yc config list` BEFORE every apply.
- **Cost overrun via burstable CPU**: if traffic spikes before you
  upgrade tier, YC silently consumes burst credits and the next
  month's bill jumps. Set up budget alerts in YC Billing.

## Rotation

The Terraform-managed creds rotate by `tofu taint` + `tofu apply`
(see `docs/secrets-rotation.md`). The bootstrap deployer keys
themselves rotate via the special procedure under "Deployer SA
static-access-keys" (chicken-and-egg dance — schedule for a
maintenance window).

## See also

- `infra-plan.md` I16, I27-4, I27-6, I28 (Terraform), I30 (Lockbox)
- [`docs/runbooks/disaster-recovery.md`](../runbooks/disaster-recovery.md)
- [`docs/secrets-rotation.md`](../secrets-rotation.md)
- Yandex Cloud docs: https://yandex.cloud/ru/docs
