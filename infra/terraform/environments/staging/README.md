# environments/staging

Full staging stack — composes 6 modules: `vpc → vm → pg → redis →
media_bucket → app_env (lockbox)`.

## What gets created

| resource                            | spec                                         | est. ₽/mo |
|-------------------------------------|----------------------------------------------|-----------|
| `qleex-staging-net` VPC + subnet    | 10.20.0.0/24, single zone                    | 0         |
| `qleex-staging-vm`                  | 2 vCPU @ 50% / 4 GB RAM / 40 GB SSD, preemptible | ~600    |
| `qleex-staging-pg`                  | s3-c2-m4 (2 vCPU / 4 GB) / 20 GB SSD, PRESTABLE | ~2 000   |
| `qleex-staging-redis`               | hm3-c2-m4 (2 vCPU / 4 GB) / 16 GB SSD, AOF=OFF | ~1 200   |
| `qleex-staging-media` bucket        | public-read, no versioning, CORS for staging.qleex.com domains | <50 |
| `qleex-staging-app-env` Lockbox     | KMS key + secret + 1 version                 | ~30       |
| **Total**                           |                                              | **~4 000** |

Source: Yandex Cloud calculator, 2026-04. Preemptible VM saves ~70%
vs. always-on; staging assumes occasional restart is fine.

## Apply

```bash
# 0. Auth (once per shell). Loads AWS_* + YC_SERVICE_ACCOUNT_KEY_FILE.
eval "$(yc lockbox payload get --name qleex-bootstrap-deployer --format json | \
  jq -r '.entries[] | "export \(.key)=\(.text_value)"')"
export AWS_DEFAULT_REGION=ru-central1
export YC_SERVICE_ACCOUNT_KEY_FILE=$HOME/qleex-deployer.json   # the file you set as YC_SA_JSON_KEY

# 1. tfvars.
cd infra/terraform/environments/staging
cp terraform.tfvars.example terraform.tfvars
${EDITOR:-vim} terraform.tfvars

# 2. Plan.
tofu init
tofu plan

# 3. Apply (~5-10 min — Managed PG and Redis dominate the wall clock).
tofu apply
```

## Post-apply checklist

- [ ] DNS records — out of scope for W6.6, wired manually until prod
      apex zone exists. Point `staging.qleex.com` (and subdomains)
      A-records at the value of `tofu output vm_external_ip`.
- [ ] First-time SSH: `ssh ubuntu@$(tofu output -raw vm_external_ip)`.
      Cloud-init takes ~2-3 min on first boot. Check `/var/log/cloud-init-output.log`.
- [ ] Pull deploy artefacts onto the VM. Out of scope for W6.6; covered
      by the deploy workflow (I16) and `fetch-secrets.sh` (W6.7).

## Tightening for "real" staging

The defaults bias toward "easy to apply, easy to throw away". Once
staging is hosting real traffic:

- `admin_ssh_cidrs` — replace `0.0.0.0/0` with operator IPs.
- `redis.tls_enabled` — flip to `true` and rebuild client to connect on 6380.
- `redis.persistence_mode` — switch to `ON` if you start running
  rate-limit tests that need bucket survival across restarts.
- `vm.preemptible` — flip to `false` if interruptions break your dev loop.

## State

Stored in `qleex-prod-tfstate` bucket at key
`environments/staging/terraform.tfstate`. Native S3 lockfile; concurrent
applies serialise on the lock object.

## Destroy

```bash
tofu destroy
```

Costs nothing once destroyed. Lockbox secrets are soft-deleted with a
7-day grace; if you re-apply within a week the secret will re-appear
with new random passwords (since `random_password` regenerates on
recreate).
