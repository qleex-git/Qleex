# Qleex Infrastructure (OpenTofu / Yandex Cloud)

> **Status:** W6.6. Bootstrap + 7 modules + remote state + **staging
> composition live**. Prod composition deferred to a later wave.

OpenTofu (open-source Terraform fork) manages Yandex Cloud resources for
both `prod` and `staging`. Each environment is a separate root with its
own state file; modules are shared from `infra/terraform/modules/`.

```
infra/
├── cloud-init/
│   └── vm-bootstrap.yaml   # first-boot: docker + nginx + certbot + yc CLI + ufw
└── terraform/
    ├── .tool-versions      # asdf/mise pin: opentofu 1.10.7
    ├── bootstrap/          # one-time: state bucket + deployer SA + Lockbox
    ├── environments/
    │   ├── prod/           # provider probe only — composition deferred
    │   └── staging/        # full stack: vpc + vm + pg + redis + s3 + lockbox
    └── modules/
        ├── vpc/  s3/  lockbox/
        ├── pg/   redis/  vm/   dns/
        └── README.md       # composition order + conventions
```

## Why OpenTofu, not Terraform

HashiCorp's BUSL relicense (Aug 2023) makes the Terraform binary unsafe
for commercial CI/CD without paid Enterprise. OpenTofu is the Linux
Foundation fork, MPL-licensed, drop-in compatible with the same
provider/state format. We pin via `.tool-versions` so contributors using
mise/asdf get the right binary; contributors with vanilla Terraform CLI
≥1.6 will mostly work, but CI runs OpenTofu.

## First-time bootstrap

The state bucket has to exist before any environment root can use the
`s3` backend. Run `bootstrap/` once with local state, then migrate.

1. Install OpenTofu: `mise install` (or `brew install opentofu`).
2. Install yc CLI: `curl -sSL https://storage.yandexcloud.net/yandexcloud-yc/install.sh | bash`.
3. `yc init` — authenticate as a human with owner/editor on the folder.
4. Confirm IDs: `yc config list` → use these for `cloud_id`/`folder_id`.
5. **Bootstrap** — see [`bootstrap/README.md`](bootstrap/README.md) for
   the full chicken-and-egg flow. TL;DR:
   ```bash
   cd bootstrap
   cp terraform.tfvars.example terraform.tfvars
   ${EDITOR:-vim} terraform.tfvars
   tofu init && tofu apply
   # then uncomment backend block in versions.tf and:
   tofu init -migrate-state
   ```
6. **Environment** — once the bucket exists:
   ```bash
   # Export deployer keys for the s3 backend.
   eval "$(yc lockbox payload get --name qleex-bootstrap-deployer --format json | \
     jq -r '.entries[] | "export \(.key)=\(.text_value)"')"
   export AWS_DEFAULT_REGION=ru-central1

   cd ../environments/staging
   cp terraform.tfvars.example terraform.tfvars
   tofu init       # auto-pulls state from qleex-prod-tfstate
   tofu plan       # no-op until W6.6 wires modules
   ```

## Auth

Provider auth resolution order (yandex-cloud/yandex provider):

1. `YC_TOKEN` — short-lived IAM token from `yc iam create-token`. Best
   for one-shot local commands.
2. `YC_SERVICE_ACCOUNT_KEY_FILE` — path to JSON key created via
   `yc iam key create --service-account-name terraform-deployer`. Best
   for CI; the file should never reach the repo (`.gitignore` covers
   `*.json.key` and `sa-key-*.json`).
3. `~/.config/yandex-cloud/config.yaml` — yc CLI profile. Best for local
   dev once `yc init` is done.

Required service-account roles for `terraform-deployer` (set with
`yc resource-manager folder add-access-binding`):

- `editor` on the target folder (CRUD on most resources)
- `vpc.admin` (subnets, security groups)
- `compute.admin` (VMs)
- `mdb.admin` (Managed PostgreSQL — once `pg` module lands)
- `kms.admin` + `lockbox.admin` (W6.3 secret backend)
- `storage.admin` (Object Storage — W6.3 state bucket + media bucket)

## Workflow

| Action          | prod                                         | staging                       |
|-----------------|----------------------------------------------|-------------------------------|
| Plan on PR      | `terraform-plan.yml` posts diff (W6.5)       | same                          |
| Apply           | manual `terraform-apply.yml` + reviewer (W6.5) | dispatch from any green main |
| Destroy         | never automated                              | OK if needed                  |

## Conventions

- Every resource gets `labels = { environment = var.environment, managed_by = "opentofu" }`.
- Resource names suffixed with `-${var.environment}` so prod and staging
  can coexist in the same cloud-folder if needed.
- `terraform.tfvars` is per-developer, never committed.
- State is local until W6.3; once remote backend is wired, never run
  `tofu state rm` without writing a follow-up note in `docs/runbooks/`.
