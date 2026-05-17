resource "random_password" "jwt_secret" {
  length  = 64
  special = false
}

resource "random_password" "otp_pepper" {
  length  = 32
  special = false
}

# PR-§11.5 — RFC 8058 List-Unsubscribe HMAC signing key.
# 48 bytes base64 → ~64 chars; ≥32 bytes required by UnsubscribeProperties.
# Special chars excluded so the value survives docker-compose env
# substitution + JDBC URL escaping unchanged (matches JWT_SECRET pattern).
resource "random_password" "unsubscribe_hmac_secret" {
  length  = 64
  special = false
}

# One Lockbox bundle per environment. The VM's SA already has
# lockbox.payloadViewer at the folder level (granted in the vm module),
# so it can read this secret without an explicit per-secret binding.
module "app_env" {
  source = "../../modules/lockbox"

  environment = var.environment
  folder_id   = var.folder_id
  name        = "app-env"
  description = "Backend env bundle for ${var.environment}. Read by VM via fetch-secrets.sh."

  entries = merge(
    {
      # Auto-generated app secrets — rotate by tainting the random_password resources.
      JWT_SECRET               = random_password.jwt_secret.result
      OTP_PEPPER               = random_password.otp_pepper.result
      UNSUBSCRIBE_HMAC_SECRET  = random_password.unsubscribe_hmac_secret.result

      # PostgreSQL
      DATABASE_URL      = module.pg.connection_url
      DATABASE_USERNAME = module.pg.database_user
      DATABASE_PASSWORD = module.pg.database_password

      # Redis
      REDIS_HOST     = module.redis.host_fqdn
      REDIS_PORT     = tostring(module.redis.port)
      REDIS_PASSWORD = module.redis.password

      # Object Storage (media bucket)
      S3_BUCKET     = module.media_bucket.bucket_name
      S3_ACCESS_KEY = module.media_bucket.access_key
      S3_SECRET_KEY = module.media_bucket.secret_key
      S3_ENDPOINT   = module.media_bucket.endpoint
      S3_REGION     = "ru-central1"

      # Spring profile
      SPRING_PROFILES_ACTIVE = "staging"
    },
    var.external_secrets,
  )

  labels = local.labels
}
