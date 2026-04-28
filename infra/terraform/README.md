# Qleex Infrastructure (OpenTofu / Yandex Cloud)

> **Status:** W6.1 bootstrap. No real resources yet — modules and remote
> state land in W6.2 / W6.3.

OpenTofu (open-source Terraform fork) manages Yandex Cloud resources for
both `prod` and `staging`. Each environment is a separate root with its
own backend; modules are shared from `infra/terraform/modules/`.

```
infra/terraform/
├── .tool-versions          # asdf/mise pin: opentofu 1.10.7
├── environments/
│   ├── prod/               # production root — apply with caution
│   │   ├── versions.tf
│   │   ├── main.tf
│   │   ├── variables.tf
│   │   └── terraform.tfvars.example
│   └── staging/            # staging root — apply freely
└── modules/                # vpc, vm, pg, redis, s3, dns, lockbox (W6.2)
```

## Why OpenTofu, not Terraform

HashiCorp's BUSL relicense (Aug 2023) makes the Terraform binary unsafe
for commercial CI/CD without paid Enterprise. OpenTofu is the Linux
Foundation fork, MPL-licensed, drop-in compatible with the same
provider/state format. We pin via `.tool-versions` so contributors using
mise/asdf get the right binary; contributors with vanilla Terraform CLI
≥1.6 will mostly work, but CI runs OpenTofu.

## First-time bootstrap

1. Install OpenTofu: `mise install` (or `brew install opentofu`).
2. Install yc CLI: `curl -sSL https://storage.yandexcloud.net/yandexcloud-yc/install.sh | bash`.
3. Authenticate yc CLI: `yc init` (interactive — pick cloud + folder).
4. Confirm IDs: `yc config list` → use these for `cloud_id` / `folder_id`.
5. `cd infra/terraform/environments/staging`
6. `cp terraform.tfvars.example terraform.tfvars` and fill in IDs.
7. `tofu init` (downloads provider, ~50 MB).
8. `tofu plan` — first plan should print `folder_name` from the data
   source. If you see an auth error, see [Auth](#auth) below.

No resources exist yet, so `tofu apply` is a no-op until W6.2 introduces
modules.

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
