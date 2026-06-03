# ── Container Registry ───────────────────────────────────────────────
# Holds the qleex-backend + qleex-frontend images that docker-compose.prod.yml
# pulls. Both repos' deploy workflows (Qleex/.github/workflows/deploy.yml and
# qleex-web/.github/workflows/deploy-frontend.yml) build → push here →
# cosign-sign → trivy-scan → SSH `docker compose pull/up`.
#
# Auth model:
#   - CI pushes  → `ci_pusher` SA (authorized JSON key → GitHub secret
#     YC_SA_JSON_CREDENTIALS; `docker login --username json_key`).
#   - VM pulls   → the VM's attached SA (module.vm) gets images.puller, so the
#     VM authenticates via instance metadata (no key file on disk needed).
resource "yandex_container_registry" "this" {
  name      = "qleex-prod"
  folder_id = var.folder_id
  labels    = local.labels
}

# ── CI pusher SA + authorized key ────────────────────────────────────
resource "yandex_iam_service_account" "ci_pusher" {
  name        = "qleex-prod-ci-pusher"
  folder_id   = var.folder_id
  description = "CI image push to the prod Container Registry (GitHub Actions deploy workflows)."
}

resource "yandex_container_registry_iam_binding" "pusher" {
  registry_id = yandex_container_registry.this.id
  role        = "container-registry.images.pusher"
  members     = ["serviceAccount:${yandex_iam_service_account.ci_pusher.id}"]
}

resource "yandex_iam_service_account_key" "ci_pusher_key" {
  service_account_id = yandex_iam_service_account.ci_pusher.id
  description        = "Authorized key for GitHub Actions docker login (json_key)."
}

# ── VM pull access ───────────────────────────────────────────────────
resource "yandex_container_registry_iam_binding" "puller" {
  registry_id = yandex_container_registry.this.id
  role        = "container-registry.images.puller"
  members     = ["serviceAccount:${module.vm.service_account_id}"]
}

# ── Outputs ──────────────────────────────────────────────────────────
output "registry_id" {
  description = "YCR_REGISTRY_ID GitHub secret + the cr.yandex/<id>/ prefix in BACKEND_IMAGE/FRONTEND_IMAGE."
  value       = yandex_container_registry.this.id
}

output "ci_pusher_key_json" {
  description = "YC_SA_JSON_CREDENTIALS GitHub secret — feed to `docker login --username json_key`."
  sensitive   = true
  value = jsonencode({
    id                 = yandex_iam_service_account_key.ci_pusher_key.id
    service_account_id = yandex_iam_service_account_key.ci_pusher_key.service_account_id
    created_at         = yandex_iam_service_account_key.ci_pusher_key.created_at
    key_algorithm      = yandex_iam_service_account_key.ci_pusher_key.key_algorithm
    public_key         = yandex_iam_service_account_key.ci_pusher_key.public_key
    private_key        = yandex_iam_service_account_key.ci_pusher_key.private_key
  })
}
