# module: lockbox

KMS-backed secret store. One module call = one logical secret bundle
(e.g. "app-env", "tbank", "telegram-bots"). The bundle's keys land in
the same Lockbox secret; the VM's `fetch-secrets.sh` (W6.7) pulls them
all in one `yc lockbox payload get` call.

## Usage

```hcl
module "app_env" {
  source      = "../../modules/lockbox"
  environment = "prod"
  folder_id   = var.folder_id
  name        = "app-env"
  description = "Backend env vars — JWT_SECRET, OTP_PEPPER, etc."

  entries = {
    JWT_SECRET   = random_password.jwt.result
    OTP_PEPPER   = random_password.pepper.result
    DATABASE_URL = module.pg.connection_url
    S3_ACCESS_KEY = module.media_bucket.access_key
  }
}
```

## Notes

- `entries` is marked sensitive — values won't appear in plan output.
- Rotation period on the KMS key is 365d (Yandex default minimum).
  Lockbox secret versions don't auto-rotate; replacing `entries` creates
  a new version, and `yc lockbox payload get` returns the latest.
- The VM's service account needs `lockbox.payloadViewer` on the secret
  to read it. That binding lives in the `vm` module.
- Don't put binary blobs here — use `binary_value` instead of
  `text_value` and extend the module if needed.
