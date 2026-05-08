provider "yandex" {
  cloud_id  = var.cloud_id
  folder_id = var.folder_id
  zone      = var.zone
}

locals {
  labels = {
    environment = "bootstrap"
    managed_by  = "opentofu"
    purpose     = "tfstate-storage"
  }
}

# State bucket — versioning ON so a botched `tofu state push` can be
# rewound. public_read OFF; only the deployer SA touches this.
#
# enforce_signed_writes=false: the default policy denies PutObject when
# aws:userid != bucket SA's ID, which prevents tofu's state-lock writes
# from succeeding (Yandex Object Storage's aws:userid resolution for
# static-key auth doesn't seem to populate the way AWS does — the
# DENY matches even for the bucket SA's own keys, so writes get 403).
# anonymous_access_flags={read=false,list=false} already makes this
# bucket private; the policy is redundant defence-in-depth here.
module "tfstate_bucket" {
  source = "../modules/s3"

  environment               = "prod" # bucket lives under prod folder; one bucket serves both envs
  folder_id                 = var.folder_id
  purpose                   = "tfstate"
  public_read               = false
  versioning                = true
  cors_origins              = []
  lifecycle_expiration_days = 0
  enforce_signed_writes     = false
}

# Deployer service account — what CI uses to plan/apply. Owns both state
# bucket access (storage.admin) and broad provisioning powers. Static
# keys feed both the s3 backend (state ops) and the yandex provider
# (resource ops).
resource "yandex_iam_service_account" "deployer" {
  name        = "qleex-deployer"
  description = "Terraform/OpenTofu deployer — used by CI to provision Qleex infra."
  folder_id   = var.folder_id
}

# Folder-level role grants. Each *.admin role covers a single resource
# family; together they give Terraform exactly what it needs to plan/
# apply the modules. NO `editor` — combined with `iam.serviceAccounts.admin`
# below, `editor` would let a leaked deployer key trivially escalate
# (create new SA, grant owner, generate key, operate outside scope).
# The explicit role list is auditable; if a future module needs a role
# not in this set, the apply fails loudly and we add it here.
resource "yandex_resourcemanager_folder_iam_member" "deployer_roles" {
  for_each = toset([
    "storage.admin",
    "kms.admin",
    "lockbox.admin",
    "compute.admin",
    "vpc.admin",
    "mdb.admin",
    "iam.serviceAccounts.admin",
    "logging.admin",
    "monitoring.admin",
    "dns.admin",
    "container-registry.admin",
  ])

  folder_id = var.folder_id
  role      = each.key
  member    = "serviceAccount:${yandex_iam_service_account.deployer.id}"
}

resource "yandex_iam_service_account_static_access_key" "deployer" {
  service_account_id = yandex_iam_service_account.deployer.id
  description        = "Static keys for the deployer SA — pushed to Lockbox below."

  depends_on = [yandex_resourcemanager_folder_iam_member.deployer_roles]
}

# Lockbox bundle holding the deployer SA's static keys + a hint at the
# state bucket name. CI's first step is `yc lockbox payload get
# --name qleex-bootstrap-deployer` to populate AWS_ACCESS_KEY_ID +
# AWS_SECRET_ACCESS_KEY for the s3 backend.
module "deployer_lockbox" {
  source = "../modules/lockbox"

  environment = "bootstrap"
  folder_id   = var.folder_id
  name        = "deployer"
  description = "Deployer SA static keys + state bucket coords. Read by CI."

  entries = {
    AWS_ACCESS_KEY_ID     = yandex_iam_service_account_static_access_key.deployer.access_key
    AWS_SECRET_ACCESS_KEY = yandex_iam_service_account_static_access_key.deployer.secret_key
    YC_TFSTATE_BUCKET     = module.tfstate_bucket.bucket_name
    YC_TFSTATE_ENDPOINT   = module.tfstate_bucket.endpoint
    YC_TFSTATE_REGION     = "ru-central1"
  }

  labels = local.labels
}
