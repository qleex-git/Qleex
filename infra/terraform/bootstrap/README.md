# bootstrap — state bucket + deployer SA + Lockbox

This stack creates the chicken-and-egg infra: the state bucket itself,
the deployer service account that subsequent stacks use, and a Lockbox
holding the deployer's static keys.

It runs **once**, then its state is migrated into the very bucket it
just created.

## What it provisions

| resource                        | purpose                                                  |
|---------------------------------|----------------------------------------------------------|
| `qleex-prod-tfstate` bucket     | Versioned, private; holds `bootstrap/`, `prod/`, `staging/` state files. |
| `qleex-deployer` SA             | The "Terraform user" — used by CI for plan/apply.       |
| Folder IAM bindings             | storage/kms/lockbox/compute/vpc/mdb/iam-sa/logging/monitoring/dns/cr admin + editor. |
| Static access key               | Pinned to the deployer SA; rotated manually.             |
| `qleex-bootstrap-deployer` Lockbox | Holds AWS_ACCESS_KEY_ID + AWS_SECRET_ACCESS_KEY + bucket coords. |

## State locking

OpenTofu 1.10+ supports native S3 lockfile locking via
`use_lockfile = true` in the backend block. No DynamoDB-API service
needed (Yandex doesn't ship one anyway). When `tofu plan` runs, it
writes `*.tflock` next to the state file; concurrent runs see the lock
and refuse to start.

## First-time bootstrap (chicken-and-egg)

```bash
# Authenticate yc CLI as a human with owner/editor on the folder.
yc init

cd infra/terraform/bootstrap
cp terraform.tfvars.example terraform.tfvars
${EDITOR:-vim} terraform.tfvars   # fill cloud_id + folder_id

tofu init                          # local backend (no `backend "s3"` yet)
tofu apply                         # creates bucket + SA + Lockbox

# Capture the deployer keys from Lockbox to local env, then migrate state:
SECRET_ID=$(tofu output -raw deployer_lockbox_secret_id)
eval "$(yc lockbox payload get --id "$SECRET_ID" --format json | \
  jq -r '.entries[] | "export \(.key)=\(.text_value)"')"
export AWS_DEFAULT_REGION=ru-central1

# Now uncomment the `backend "s3"` block in versions.tf, then:
tofu init -migrate-state           # uploads local state into the bucket

# Local state file (.tfstate) can now be deleted; remote is canonical.
rm terraform.tfstate terraform.tfstate.backup
```

Subsequent `tofu plan/apply` in this directory uses the remote backend.

## Wire CI

After bootstrap exists, CI needs to authenticate as the deployer SA.
The workflows in `.github/workflows/terraform-{plan,apply}.yml` expect
one secret + two vars at the repo level (Settings → Secrets and
variables → Actions):

| name              | scope  | source                                                              |
|-------------------|--------|---------------------------------------------------------------------|
| `YC_SA_JSON_KEY`  | secret | One-off `yc iam key create` JSON — see below                        |
| `YC_FOLDER_ID`    | var    | `tofu output folder_name` after env apply, or `yc config get folder-id` |
| `YC_CLOUD_ID`     | var    | `yc config get cloud-id`                                            |

The deployer SA's static-access-key (S3 backend creds) lives in Lockbox
and is fetched at every CI run; the JSON key (yc CLI / yandex provider
auth) is the one piece that has to live in GitHub.

### Create the JSON key (one-time)

```bash
yc iam key create \
  --service-account-name qleex-deployer \
  --output qleex-deployer.json \
  --description "GitHub Actions auth"

# Paste the contents of qleex-deployer.json into the YC_SA_JSON_KEY secret.
gh secret set YC_SA_JSON_KEY < qleex-deployer.json

# Then DELETE the local file.
shred -u qleex-deployer.json
```

### Configure GitHub Environments

Two environments — names must match what the workflow expects:

- **`prod`** — required reviewers (≥1 from infra owners), 5-minute
  wait timer. Used by `apply prod` and `apply bootstrap` runs.
- **`staging`** — no protection rules; auto-applies.

## Day-to-day (post-bootstrap)

You almost never run this stack again. The few cases:

- **Adding a folder-level role to the deployer SA** — edit
  `deployer_roles` in `main.tf`, plan, apply.
- **Rotating deployer keys** — `tofu taint
  yandex_iam_service_account_static_access_key.deployer`, apply, then
  re-export keys to your local env.
- **Migrating to a new state bucket** — out of scope; document a runbook
  if it ever happens.

## Disaster recovery

If the state bucket is deleted (don't), versioning gives you 30 days of
soft-delete in YOS. Recover with:

```bash
yc storage bucket undelete qleex-prod-tfstate
```

If the bucket is gone for good, the bootstrap state is lost. Recovery
path: re-run bootstrap with `tofu import` to attach existing IAM/SA
resources without recreating them.

## Why one bucket, not per-environment

Per-env buckets quadruple the bootstrap surface for marginal
isolation — both prod and staging are managed by the same deployer SA
anyway. The state files are namespaced by key prefix
(`environments/prod/`, `environments/staging/`), and YOS object-level
permissions can be tightened later if we ever introduce a separate
prod-only deployer.
